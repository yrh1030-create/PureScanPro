package com.purescan.pro.ui.merge

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.purescan.pro.appContainer
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.CardType
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.PageMergeUtils
import com.purescan.pro.utils.Quad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 拼页模式 */
enum class MergeMode(val label: String, val slots: Int, val card: CardType?) {
    ID_CARD("身份证正反面", 2, CardType.ID_CARD),
    DRIVER("驾驶证正副本", 2, CardType.DRIVER_LICENSE),
    PASSPORT("护照", 2, CardType.PASSPORT),
    CERT("A4 通用双面证件 / 资格证（建造师证、安全员证等）", 2, CardType.GENERIC),
    INVOICE2("2 张发票/凭证拼一页 A4（上下排列）", 2, null),
    INVOICE4("4 张发票/凭证/小票拼一页 A4（2×2）", 4, null);

    val isCard get() = card != null

    fun slotLabel(i: Int): String = when {
        card != null -> if (i == 0) card.frontLabel else card.backLabel
        else -> "第 ${i + 1} 张"
    }
}

@OptIn(FlowPreview::class)
class MergeViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository
    val mode: MergeMode = runCatching { MergeMode.valueOf(state.get<String>("mode") ?: "") }.getOrDefault(MergeMode.ID_CARD)

    val slots = MutableStateFlow<List<String?>>(List(mode.slots) { null })
    val watermarkOn = MutableStateFlow(false)
    val watermarkText = MutableStateFlow("仅限 XX 项目/财务备案使用")
    val preview = MutableStateFlow<ImageBitmap?>(null)
    val busy = MutableStateFlow(false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** 证件模式：正面拍完后自动引导拍反面 */
    val autoNextSlot = MutableStateFlow<Int?>(null)

    /** 等待相机 / 相册返回结果的槽位 */
    var pendingSlot: Int = 0

    /** 相册图片裁剪编辑状态 */
    class CropState(val file: File, val bitmap: ImageBitmap, val initial: Quad, val auto: Quad?)

    val cropState = MutableStateFlow<CropState?>(null)

    private var previewBitmap: Bitmap? = null

    init {
        viewModelScope.launch {
            combine(slots, watermarkOn, watermarkText) { s, on, t -> Triple(s, on, t) }
                .debounce(150)
                .collectLatest { (s, on, t) ->
                    val bmp = withContext(Dispatchers.Default) { render(s, if (on) t else null, 60) }
                    // 旧预览图交给 GC 回收，避免 UI 仍在绘制时被 recycle
                    previewBitmap = bmp
                    preview.value = bmp.asImageBitmap()
                }
        }
    }

    private fun render(paths: List<String?>, watermark: String?, dpi: Int): Bitmap {
        val maxSide = if (dpi <= 80) 900 else 2400
        val bitmaps = paths.map { p -> p?.let { BitmapUtils.decodeSampled(it, maxSide) } }
        try {
            return if (mode.card != null) {
                PageMergeUtils.mergeCard(bitmaps.getOrNull(0), bitmaps.getOrNull(1), mode.card, dpi, watermark)
            } else {
                PageMergeUtils.mergeTiles(bitmaps, mode.slots, dpi, watermark)
            }
        } finally {
            bitmaps.forEach { it?.recycle() }
        }
    }

    /** 相机单张模式返回（已裁剪 + 增强） */
    fun onCameraResult(path: String) {
        setSlot(pendingSlot, path)
    }

    private fun setSlot(i: Int, path: String) {
        val list = slots.value.toMutableList()
        if (i !in list.indices) return
        list[i] = path
        slots.value = list
        if (mode.isCard && i == 0 && list[1] == null) autoNextSlot.value = 1
    }

    fun clearSlot(i: Int) {
        val list = slots.value.toMutableList()
        list[i] = null
        slots.value = list
    }

    fun swap(i: Int, j: Int) {
        val list = slots.value.toMutableList()
        if (i !in list.indices || j !in list.indices) return
        val t = list[i]
        list[i] = list[j]
        list[j] = t
        slots.value = list
    }

    /** 相册选择 -> 自动检测四角 -> 打开裁剪编辑 */
    fun loadFromGallery(uri: Uri) = viewModelScope.launch {
        busy.value = true
        try {
            val f = repo.store.newMergeFile()
            withContext(Dispatchers.IO) { BitmapUtils.copyUriToFile(getApplication(), uri, f) }
            val prev = withContext(Dispatchers.Default) { BitmapUtils.decodeSampled(f.path, 1600) }
            if (prev == null) {
                messages.emit("图片读取失败")
                return@launch
            }
            val auto = withContext(Dispatchers.Default) { DocumentEdgeDetector.detect(prev) }
            cropState.value = CropState(f, prev.asImageBitmap(), auto ?: Quad.FULL, auto)
        } finally {
            busy.value = false
        }
    }

    fun applyCrop(q: Quad) = viewModelScope.launch {
        val c = cropState.value ?: return@launch
        cropState.value = null
        busy.value = true
        try {
            val out = withContext(Dispatchers.Default) {
                val bmp = DocumentEdgeDetector.cropFile(c.file.path, q, autoDetect = false, maxSide = 2400) ?: return@withContext null
                val f = if (mode.isCard) FilterType.ENHANCE else FilterType.RED_STAMP
                val enhanced = ImageFilterUtils.apply(bmp, f)
                if (enhanced !== bmp) bmp.recycle()
                val o = repo.store.newMergeFile()
                BitmapUtils.saveJpeg(enhanced, o, 93)
                enhanced.recycle()
                c.file.delete()
                o.path
            }
            if (out == null) messages.emit("处理失败") else setSlot(pendingSlot, out)
        } finally {
            busy.value = false
        }
    }

    fun cancelCrop() {
        cropState.value?.file?.delete()
        cropState.value = null
    }

    /** 生成 200dpi A4 并保存为新文档 */
    fun save(onDone: (Long) -> Unit) = viewModelScope.launch {
        if (slots.value.all { it == null }) {
            messages.emit("请先添加图片")
            return@launch
        }
        busy.value = true
        try {
            val wm = if (watermarkOn.value) watermarkText.value.takeIf { it.isNotBlank() } else null
            val bmp = withContext(Dispatchers.Default) { render(slots.value, wm, 200) }
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            val title = when (mode) {
                MergeMode.ID_CARD -> "身份证合拼 $date"
                MergeMode.DRIVER -> "驾驶证合拼 $date"
                MergeMode.PASSPORT -> "护照合拼 $date"
                MergeMode.CERT -> "证件合拼 $date"
                MergeMode.INVOICE2, MergeMode.INVOICE4 -> "票据拼页 $date"
            }
            val id = repo.createDocumentWithBitmap(title, if (mode.isCard) "证件" else "财务票据", bmp)
            bmp.recycle()
            onDone(id)
        } catch (e: Exception) {
            messages.emit("保存失败：${e.message}")
        } finally {
            busy.value = false
        }
    }
}
