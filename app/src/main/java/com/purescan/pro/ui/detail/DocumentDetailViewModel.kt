package com.purescan.pro.ui.detail

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.purescan.pro.appContainer
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.components.BusyState
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.PdfExportUtils
import com.purescan.pro.utils.ShareUtils
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class DocumentDetailViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {

    val docId: Long = state.get<Long>("docId") ?: -1L
    private val repo = app.appContainer.repository

    val document = repo.observeDocument(docId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pages = repo.observePages(docId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList<PageEntity>())
    val categories = repo.observeCategories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val busy = MutableStateFlow<BusyState?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    data class ExportResult(val title: String, val files: List<File>, val note: String? = null)

    val exportResult = MutableStateFlow<ExportResult?>(null)
    val otherDocs = MutableStateFlow<List<DocumentWithInfo>?>(null)

    fun rename(title: String) = viewModelScope.launch { repo.rename(docId, title) }
    fun setCategory(c: String) = viewModelScope.launch { repo.setCategory(docId, c) }

    fun rotate(ids: List<Long>, delta: Int) = viewModelScope.launch { repo.rotatePages(ids, delta) }

    fun reverse() = viewModelScope.launch {
        repo.reverse(docId)
        messages.emit("已反转页序")
    }

    fun reorder(ids: List<Long>) = viewModelScope.launch { repo.reorder(docId, ids) }

    fun deletePages(ids: List<Long>) = viewModelScope.launch {
        repo.deletePages(ids)
        messages.emit("已删除 ${ids.size} 页")
    }

    fun setFilter(ids: List<Long>, filter: FilterType, scanSim: Boolean) = viewModelScope.launch {
        val ps = pages.value.filter { it.id in ids }
        val simChanged = ps.filter { it.scanSim != scanSim }.map { it.id }
        repo.setFilter(ids, filter)
        if (simChanged.isNotEmpty()) repo.setScanSim(simChanged, scanSim)
        messages.emit("已对 ${ids.size} 页应用「${filter.label}」" + if (scanSim) " + 仿真扫描" else "")
    }

    fun toggleAi(ids: List<Long>) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        val ps = pages.value.filter { it.id in ids }
        val on = !ps.all { it.aiEnhance }
        repo.setAiEnhance(ids, on)
        messages.emit(if (on) "AI 增强已开启（${ids.size} 页），后台处理中…" else "已关闭 AI 增强（${ids.size} 页）")
    }

    fun addScanned(uris: List<Uri>, insertAt: Int?) = viewModelScope.launch {
        busy.value = BusyState("正在加入扫描页…", 0f)
        try {
            repo.addUriPages(docId, uris, insertAt, autoCrop = false) { d, t -> busy.value = BusyState("正在加入扫描页 $d/$t", d.toFloat() / t) }
        } finally {
            busy.value = null
        }
    }

    fun addGallery(uris: List<Uri>, insertAt: Int?) = viewModelScope.launch {
        busy.value = BusyState("正在导入图片…", 0f)
        try {
            repo.addUriPages(docId, uris, insertAt, autoCrop = true) { d, t -> busy.value = BusyState("正在导入图片 $d/$t", d.toFloat() / t) }
        } finally {
            busy.value = null
        }
    }

    fun loadOtherDocs() = viewModelScope.launch {
        otherDocs.value = repo.listAllDocuments().filter { it.doc.id != docId }
    }

    fun mergeFrom(otherId: Long) = viewModelScope.launch {
        busy.value = BusyState("正在合并…")
        try {
            repo.mergeDocuments(otherId, docId)
            messages.emit("已合并到当前文档末尾")
        } finally {
            busy.value = null
        }
    }

    fun deleteDocument(onDone: () -> Unit) = viewModelScope.launch {
        repo.deleteDocument(docId)
        onDone()
    }

    // ---------------- 导出 ----------------

    private fun runExport(label: String, block: suspend () -> ExportResult?) = viewModelScope.launch {
        busy.value = BusyState(label, 0f)
        try {
            exportResult.value = block()
        } catch (e: Exception) {
            messages.emit("导出失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    private fun progress(label: String): (Int, Int) -> Unit = { d, t ->
        busy.value = BusyState("$label $d/$t", if (t > 0) d.toFloat() / t else null)
    }

    fun exportPdf(options: PdfExportUtils.Options) = runExport("正在生成 PDF…") {
        val f = repo.exportPdf(docId, options, progress("正在生成 PDF"))
        ExportResult("PDF 导出完成", listOf(f))
    }

    fun exportWord(editable: Boolean) = runExport(if (editable) "正在识别文字…" else "正在生成 Word…") {
        val f = if (editable) repo.exportWordText(docId, progress("正在离线识别文字"))
        else repo.exportWordImages(docId, progress("正在生成 Word 图文版"))
        ExportResult("Word 导出完成", listOf(f), if (editable) "文字由离线 OCR 识别，建议打开后校对" else null)
    }

    fun exportExcel() = runExport("正在识别表格…") {
        val (xlsx, csv) = repo.exportExcel(docId, progress("正在离线识别表格"))
        ExportResult("Excel 导出完成", listOf(xlsx, csv), "每页一个工作表；CSV 带 UTF-8 BOM，WPS/Excel 打开不乱码")
    }

    fun shareImages() = runExport("正在准备图片…") {
        val files = repo.exportImages(docId, progress("正在准备图片"))
        ExportResult("图片已生成", files)
    }

    fun saveToGallery() = viewModelScope.launch {
        busy.value = BusyState("正在保存到相册…", 0f)
        try {
            val n = repo.saveImagesToGallery(docId, progress("正在保存到相册"))
            messages.emit("已保存 $n 张图片到相册（Pictures/PureScan）")
        } catch (e: Exception) {
            messages.emit("保存失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    fun mimeOf(f: File) = ShareUtils.mimeOf(f)
}
