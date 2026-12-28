package com.purescan.pro.ui.camera

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.purescan.pro.appContainer
import com.purescan.pro.data.PageEntity
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.Quad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CameraViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository

    init {
        viewModelScope.launch(Dispatchers.Default) {
            DocumentEdgeDetector.init()
            DocumentEdgeDetector.model?.warmUp()
        }
    }

    val argDocId: Long = state.get<Long>("docId") ?: -1L
    val single: Boolean = state.get<Boolean>("single") ?: false
    val frameAspect: Float = state.get<Float>("frame") ?: 0f
    private val insertAt: Int = state.get<Int>("insertAt") ?: -1

    private val _docId = MutableStateFlow(argDocId)
    val docId: StateFlow<Long> = _docId.asStateFlow()

    val captured = MutableStateFlow(0)
    private val settings = app.appContainer.settings
    val autoShoot = settings.autoShoot
    fun toggleAutoShoot() = settings.setAutoShoot(!settings.autoShoot.value)

    val pages: StateFlow<List<PageEntity>> = _docId
        .flatMapLatest { id -> if (id <= 0) flowOf(emptyList()) else repo.observePages(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 从文档里点“重拍”进来：拍一张就返回 */
    val retakeOnly: Boolean = (state.get<Long>("retake") ?: -1L) > 0
    /** 下一次快门要替换的页；null 表示拍新的一页 */
    val retakeTarget = MutableStateFlow(state.get<Long>("retake")?.takeIf { it > 0 })
    /** 刚拍的那一页，用来显示成品 */
    val fresh = MutableStateFlow<Long?>(null)
    private var lastInserted: Long? = null

    fun deletePage(id: Long) = repo.enqueue { repo.deletePages(listOf(id)) }

    fun splitPage(id: Long) = repo.enqueue { repo.splitPage(id) }
    fun joinPages(id: Long) = repo.enqueue { repo.joinPages(id) }

    fun newRawFile(): File = if (single) repo.store.newMergeFile() else repo.store.newPageFile("raw")

    /**
     * 连拍：原图立即入库（断点续扫），裁剪 / 增强在后台排队处理，不阻塞继续拍摄。
     * 通过串行队列保证页码顺序与拍摄顺序一致。
     */
    fun addCapture(raw: File, hint: Quad?) {
        val target = retakeTarget.value
        retakeTarget.value = null
        fresh.value = target
        if (target != null) {
            repo.enqueue { repo.retakePage(target, raw) }
            return
        }
        captured.value += 1
        repo.enqueue {
            val id = ensureDoc()
            // 插页时跟在上一张后面：上一张可能已经分成两页，不能只按序号算
            val page = repo.addRawPage(
                id, raw, insertAt.takeIf { it >= 0 }, autoCrop = true, quad = null,
                after = lastInserted?.takeIf { insertAt >= 0 }, hint = hint
            )
            lastInserted = page
            fresh.value = page
        }
    }

    private suspend fun ensureDoc(): Long {
        if (_docId.value <= 0) _docId.value = repo.createDocument(repo.defaultTitle("扫描文档"))
        return _docId.value
    }

    /** 等待所有已拍页面入库，返回文档 id（未拍摄返回 -1） */
    suspend fun finish(): Long {
        repo.flushQueue()
        val id = _docId.value
        // 新建的文档拍了又全删掉：不留空文档
        if (argDocId <= 0 && id > 0 && repo.getPages(id).isEmpty()) {
            repo.deleteDocument(id)
            return -1L
        }
        return id
    }

    /**
     * 单张模式（证件 / 发票 / 单张工具）：自动切边拉平 + 增强，返回临时文件路径，不需要用户再确认。
     * @param frame 证件取景框；认出的形状和证件比例对不上时按取景框裁
     */
    suspend fun cropSingle(raw: File, frame: Quad?): String = withContext(Dispatchers.Default) {
        val src = BitmapUtils.decodeSampled(raw.path, 2400) ?: throw IOException("图片读取失败")
        val found = DocumentEdgeDetector.detectShape(src)
        val fits = found != null && (frameAspect <= 0f || run {
            val a = PageFlattener.estimateAspect(found.quad, src.width, src.height)
            maxOf(a, 1 / a) / frameAspect in 0.85f..1.18f
        })
        val shape = if (fits) found else frame?.let { PageFlattener.Shape(it) }
        val bmp = DocumentEdgeDetector.flatten(src, shape, straighten = frame == null)
        if (bmp !== src) src.recycle()
        val enhanced = ImageFilterUtils.apply(bmp, FilterType.ENHANCE)
        if (enhanced !== bmp) bmp.recycle()
        val out = repo.store.newMergeFile()
        BitmapUtils.saveJpeg(enhanced, out, 93)
        enhanced.recycle()
        raw.delete()
        out.path
    }
}
