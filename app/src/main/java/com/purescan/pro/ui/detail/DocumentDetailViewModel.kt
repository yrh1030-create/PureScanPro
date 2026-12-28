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
        messages.emit("页序已倒过来")
    }

    fun reorder(ids: List<Long>) = viewModelScope.launch { repo.reorder(docId, ids) }

    fun deletePages(ids: List<Long>) = viewModelScope.launch {
        repo.deletePages(ids)
        messages.emit("已删除 ${ids.size} 页")
    }

    fun setFilter(ids: List<Long>, filter: FilterType) = viewModelScope.launch { repo.setFilter(ids, filter) }
    fun setScanSim(ids: List<Long>, on: Boolean) = viewModelScope.launch { repo.setScanSim(ids, on) }

    /** 分页、合页都从原始照片重新处理 */
    fun split(id: Long) = viewModelScope.launch {
        busy.value = BusyState("正在分成两页…")
        try { repo.splitPage(id) } finally { busy.value = null }
        messages.emit("已分成两页，往左滑看第二页")
    }

    fun join(id: Long) = viewModelScope.launch {
        busy.value = BusyState("正在合回一页…")
        try { repo.joinPages(id) } finally { busy.value = null }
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
        ExportResult("PDF 好了", listOf(f))
    }

    fun exportWord(editable: Boolean) = runExport(if (editable) "正在识别文字…" else "正在生成 Word…") {
        val f = if (editable) repo.exportWordText(docId, progress("正在识别文字"))
        else repo.exportWordImages(docId, progress("正在生成 Word 图文版"))
        ExportResult("Word 好了", listOf(f), if (editable) "字是自动认的，数字、人名请核对一遍" else null)
    }

    fun exportExcel() = runExport("正在识别表格…") {
        val (xlsx, _) = repo.exportExcel(docId, progress("正在识别表格"))
        ExportResult("Excel 好了", listOf(xlsx), "金额和数字请核对一遍")
    }

    fun shareImages() = runExport("正在准备图片…") {
        val files = repo.exportImages(docId, progress("正在准备图片"))
        ExportResult("图片好了", files)
    }

    fun mimeOf(f: File) = ShareUtils.mimeOf(f)
}
