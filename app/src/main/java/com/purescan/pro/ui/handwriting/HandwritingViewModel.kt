package com.purescan.pro.ui.handwriting

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.purescan.pro.appContainer
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.HandwritingRemovalUtils
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.HandwritingRemovalUtils.BrushTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HandwritingViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {

    enum class Mode(val label: String) { COLOR("擦蓝笔、红笔"), FULL("擦全部手写") }
    enum class Tool(val label: String) { ERASER("橡皮擦"), RESTORE("涂回来"), PAN("放大看") }

    private val repo = app.appContainer.repository
    val pageId: Long = state.get<Long>("pageId") ?: -1L

    private var original: Bitmap? = null
    /** 去过阴影的成品，擦的是这一份 */
    private var paper: Bitmap? = null
    private var session: HandwritingRemovalUtils.EditSession? = null

    val originalImage = MutableStateFlow<ImageBitmap?>(null)
    val workingImage = MutableStateFlow<ImageBitmap?>(null)
    /** 每次画笔修改 +1，用于触发画布重绘 */
    val version = MutableStateFlow(0)
    val processing = MutableStateFlow(true)
    val saving = MutableStateFlow(false)
    val mode = MutableStateFlow(Mode.COLOR)
    val colorOpts = MutableStateFlow(HandwritingRemovalUtils.ColorOptions())
    val sensitivity = MutableStateFlow(0.5f)
    val tool = MutableStateFlow(Tool.ERASER)
    val brushDp = MutableStateFlow(16f)
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    init {
        viewModelScope.launch {
            val p = repo.getPage(pageId)
            val bmp = p?.let { withContext(Dispatchers.Default) { BitmapUtils.decodeSampled(it.originalPath, 2400) } }
            if (bmp == null) {
                messages.emit("页面读取失败")
                processing.value = false
                return@launch
            }
            original = bmp
            // 选了“原图 / 彩色照片”的页不改底色
            if (FilterType.of(p.filterType) in setOf(FilterType.RED_STAMP, FilterType.BW, FilterType.GRAY)) {
                paper = withContext(Dispatchers.Default) { ImageFilterUtils.apply(bmp, FilterType.RED_STAMP) }.takeIf { it !== bmp }
            }
            originalImage.value = bmp.asImageBitmap()
            run()
        }
    }

    /** 按当前模式重新自动处理 */
    fun run() {
        val src = original ?: return
        viewModelScope.launch {
            processing.value = true
            try {
                val res = withContext(Dispatchers.Default) {
                    if (mode.value == Mode.COLOR) HandwritingRemovalUtils.removeColoredInk(src, colorOpts.value, paper)
                    else HandwritingRemovalUtils.removeAllHandwriting(src, sensitivity.value, colorOpts.value, paper)
                }
                val old = session
                val s = HandwritingRemovalUtils.EditSession(res.restoreSource, res.cleaned)
                session = s
                workingImage.value = s.working.asImageBitmap()
                bump()
                if (old != null) {
                    // 等下一帧 UI 切换到新图后再释放旧图
                    delay(600)
                    old.release()
                }
            } catch (oom: OutOfMemoryError) {
                messages.emit("内存不足，请关闭其他应用后重试")
            } catch (e: Exception) {
                messages.emit("处理失败：${e.message}")
            } finally {
                processing.value = false
            }
        }
    }

    private fun bump() {
        version.value += 1
        canUndo.value = session?.canUndo == true
        canRedo.value = session?.canRedo == true
    }

    private fun brushTool(): BrushTool? = when (tool.value) {
        Tool.ERASER -> BrushTool.ERASER
        Tool.RESTORE -> BrushTool.RESTORE
        Tool.PAN -> null
    }

    fun strokeBegin(x: Float, y: Float, radiusPx: Float): Boolean {
        val s = session ?: return false
        val t = brushTool() ?: return false
        if (processing.value) return false
        s.begin(t, x, y, radiusPx)
        bump()
        return true
    }

    fun strokeMove(x: Float, y: Float) {
        session?.move(x, y)
        bump()
    }

    fun strokeEnd() {
        session?.end()
        bump()
    }

    /** 单指画了一笔后又变成双指缩放：撤销这一小笔 */
    fun strokeCancel() {
        session?.let {
            it.end()
            it.undo()
        }
        bump()
    }

    fun undo() {
        session?.undo()
        bump()
    }

    fun redo() {
        session?.redo()
        bump()
    }

    /**
     * @param asNewDoc true：另存为“空白表格”新文档；false：覆盖当前页
     */
    fun save(asNewDoc: Boolean, onDone: (Long?) -> Unit) {
        val s = session ?: return
        viewModelScope.launch {
            saving.value = true
            val result = withContext(Dispatchers.Default) { s.result() }
            try {
                if (asNewDoc) {
                    val title = "空白表格 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
                    val id = repo.createDocumentWithBitmap(title, "空白表格", result)
                    onDone(id)
                } else {
                    repo.replaceOriginal(pageId, result)
                    onDone(null)
                }
            } catch (e: Exception) {
                messages.emit("保存失败：${e.message}")
            } finally {
                result.recycle()
                saving.value = false
            }
        }
    }

    override fun onCleared() {
        session?.release()
        original?.recycle()
        paper?.recycle()
        super.onCleared()
    }
}
