package com.purescan.pro.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.purescan.pro.ImportStyle
import com.purescan.pro.appContainer
import com.purescan.pro.data.DocumentRepository
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.data.SortMode
import com.purescan.pro.ui.components.BusyState
import com.purescan.pro.utils.BitmapUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val container = app.appContainer
    private val repo = container.repository
    val settings = container.settings

    val query = MutableStateFlow("")
    /** null 表示“全部” */
    val category = MutableStateFlow<String?>(null)

    val categories = repo.observeCategories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val documents: StateFlow<List<DocumentWithInfo>> =
        combine(query.debounce(200), category, settings.sortMode) { q, c, s -> Triple(q, c, s) }
            .flatMapLatest { (q, c, s) -> repo.observeDocuments(q, c, s) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 首页“最近文档”：不受搜索和分类筛选影响 */
    val recent: StateFlow<List<DocumentWithInfo>> = repo.observeDocuments("", null, SortMode.UPDATED)
        .map { it.take(12) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val organizing: StateFlow<Set<Long>> = repo.organizing

    val busy = MutableStateFlow<BusyState?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun setSort(s: SortMode) = settings.setSortMode(s)
    fun toggleGrid() = settings.setGridView(!settings.gridView.value)

    fun rename(id: Long, title: String) = viewModelScope.launch { repo.rename(id, title) }
    fun setCategory(id: Long, c: String) = viewModelScope.launch { repo.setCategory(id, c) }
    fun togglePin(d: DocumentWithInfo) = viewModelScope.launch { repo.setPinned(d.doc.id, !d.doc.isPinned) }

    fun delete(id: Long) = viewModelScope.launch {
        repo.deleteDocument(id)
        messages.emit("已删除")
    }

    fun deleteAll(ids: Collection<Long>) = viewModelScope.launch {
        ids.forEach { repo.deleteDocument(it) }
        messages.emit("已删除 ${ids.size} 份文档")
    }

    /** 多选合并：按创建时间先后拼到最早的那份里 */
    fun mergeAll(docs: List<DocumentWithInfo>, onDone: (Long) -> Unit) = viewModelScope.launch {
        val sorted = docs.sortedBy { it.doc.createdAt }
        val target = sorted.firstOrNull() ?: return@launch
        busy.value = BusyState("正在合并…")
        try {
            sorted.drop(1).forEach { repo.mergeDocuments(it.doc.id, target.doc.id) }
            onDone(target.doc.id)
        } finally {
            busy.value = null
        }
    }

    /** 首页“去手写 / 提取文字”：单张图片直接建文档并返回页面 id，不用先进文档再找功能 */
    fun openSingle(prefix: String, path: String, onDone: (docId: Long, pageId: Long) -> Unit) = viewModelScope.launch {
        busy.value = BusyState("正在处理…")
        try {
            val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeSampled(path) } ?: throw java.io.IOException("图片读取失败")
            val id = repo.createDocumentWithBitmap(repo.defaultTitle(prefix), "", bmp)
            bmp.recycle()
            onDone(id, repo.getPages(id).first().id)
        } catch (e: Exception) {
            messages.emit("处理失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    /** 相册里选的单张图片：自动切边拉平后同上 */
    fun openSingle(prefix: String, uri: Uri, onDone: (docId: Long, pageId: Long) -> Unit) = viewModelScope.launch {
        busy.value = BusyState("正在处理…")
        try {
            val id = repo.createDocument(repo.defaultTitle(prefix))
            val page = repo.addUriPages(id, listOf(uri), null, autoCrop = true).firstOrNull()
            if (page == null) {
                repo.deleteDocument(id)
                throw java.io.IOException("图片读取失败")
            }
            repo.processPage(page) // 等它切好边再打开
            onDone(id, page)
        } catch (e: Exception) {
            messages.emit("处理失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    fun merge(sourceId: Long, targetId: Long) = viewModelScope.launch {
        busy.value = BusyState("正在合并文档…")
        try {
            repo.mergeDocuments(sourceId, targetId)
            messages.emit("合并完成")
        } finally {
            busy.value = null
        }
    }

    fun addCategory(name: String) = viewModelScope.launch {
        if (repo.addCategory(name)) messages.emit("已新建分类「$name」") else messages.emit("分类名称无效")
    }

    fun deleteCategory(name: String) = viewModelScope.launch {
        repo.deleteCategory(name)
        if (category.value == name) category.value = null
        messages.emit("已删除分类「$name」")
    }

    /** ML Kit 扫描结果 -> 新文档 */
    fun createFromScan(uris: List<Uri>, onDone: (Long) -> Unit) = viewModelScope.launch {
        busy.value = BusyState("正在保存扫描页面…", 0f)
        try {
            val id = repo.createDocument(repo.defaultTitle("扫描文档"))
            repo.addUriPages(id, uris, null, autoCrop = false) { d, t -> busy.value = BusyState("正在保存扫描页面 $d/$t", d.toFloat() / t) }
            onDone(id)
        } catch (e: Exception) {
            messages.emit("保存失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    /** 相册批量导入（自动切边 + 增强） */
    fun importGallery(uris: List<Uri>, onDone: (Long) -> Unit) = viewModelScope.launch {
        busy.value = BusyState("正在导入图片…", 0f)
        try {
            val id = repo.createDocument(repo.defaultTitle("相册导入"))
            repo.addUriPages(id, uris, null, autoCrop = true) { d, t -> busy.value = BusyState("正在导入图片 $d/$t（后台自动切边增强）", d.toFloat() / t) }
            onDone(id)
        } catch (e: Exception) {
            messages.emit("导入失败：${e.message}")
        } finally {
            busy.value = null
        }
    }

    /** Word / Excel / PDF / ZIP -> 扫描件 */
    fun importFiles(uris: List<Uri>, onDone: (Long) -> Unit) = viewModelScope.launch {
        val style = settings.importStyle.value
        val opts = DocumentRepository.ImportOptions(scanSim = style != ImportStyle.PLAIN, colorScan = style == ImportStyle.COLOR_SCAN)
        busy.value = BusyState("正在准备导入…")
        try {
            val r = repo.importExternalFiles(uris, opts) { m, p -> busy.value = BusyState(m, p) }
            if (r.skipped.isNotEmpty()) messages.emit("已导入 ${r.pages} 页，跳过：" + r.skipped.take(3).joinToString("；"))
            onDone(r.docId)
        } catch (e: Exception) {
            messages.emit("导入失败：${e.message}")
        } finally {
            busy.value = null
        }
    }
}
