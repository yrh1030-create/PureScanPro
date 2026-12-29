package com.purescan.pro.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import com.purescan.pro.AppSettings
import com.purescan.pro.FileStore
import com.purescan.pro.utils.AiEnhanceUtils
import com.purescan.pro.utils.AutoTitle
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.DigitalPicture
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.DocxToHtml
import com.purescan.pro.utils.FileImportAndScanSimUtils
import com.purescan.pro.utils.PagedHtml
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.OcrAndOfficeExportUtils
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PageSource
import com.purescan.pro.utils.PdfExportUtils
import com.purescan.pro.utils.Quad
import com.purescan.pro.utils.ShareUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 数据仓库：Room + 本地文件 + 页面处理流水线（裁剪 -> 纠偏 -> 画质检测 -> AI 增强 -> 滤镜 -> 仿真扫描）。
 * 所有重活都在 [appScope] 中执行，离开页面也不会中断；每页处理完立即落盘（断点续扫）。
 */
class DocumentRepository(
    private val context: Context,
    db: AppDatabase,
    val store: FileStore,
    private val settings: AppSettings,
    val appScope: CoroutineScope,
) {
    private val docDao = db.documentDao()
    private val pageDao = db.pageDao()
    private val categoryDao = db.categoryDao()
    val cloudSyncDao = db.cloudSyncDao()

    /** 并发渲染数：内存充足的机器 2 路，否则 1 路，防 OOM */
    private val renderSemaphore = Semaphore(if (Runtime.getRuntime().maxMemory() >= 500L * 1024 * 1024) 2 else 1)
    private val pageLocks = ConcurrentHashMap<Long, Mutex>()
    private val orderMutex = Mutex()
    private val serialQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val collator: Collator = Collator.getInstance(Locale.CHINA)

    init {
        appScope.launch {
            for (job in serialQueue) {
                try {
                    job()
                } catch (e: Exception) {
                    Log.e(TAG, "队列任务失败", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "Repository"
        val CATEGORY_KEYWORDS = linkedMapOf(
            "会议纪要" to listOf("会议纪要", "纪要", "会议记录", "例会"),
            "合同" to listOf("合同", "协议", "协议书", "甲方", "乙方"),
            "财务票据" to listOf("发票", "凭证", "报销", "收据", "付款", "支付", "记账"),
            "证件" to listOf("身份证", "驾驶证", "护照", "资格证", "建造师", "安全员", "证书"),
            "工程资料" to listOf("施工", "验收", "签证", "监理", "工程", "隐蔽", "检验批", "图纸"),
        )

        fun guessCategory(text: String): String {
            for ((cat, keys) in CATEGORY_KEYWORDS) if (keys.any { text.contains(it) }) return cat
            return ""
        }
    }

    private fun now() = System.currentTimeMillis()
    private fun lockFor(id: Long): Mutex = pageLocks.getOrPut(id) { Mutex() }

    /** 串行任务队列（保证连拍时页码顺序与拍摄顺序一致） */
    fun enqueue(block: suspend () -> Unit) {
        serialQueue.trySend(block)
    }

    suspend fun flushQueue() {
        val d = CompletableDeferred<Unit>()
        enqueue { d.complete(Unit) }
        d.await()
    }

    // =====================================================================
    // 查询
    // =====================================================================

    fun observeDocuments(query: String, category: String?, sort: SortMode): Flow<List<DocumentWithInfo>> {
        val sb = StringBuilder(
            "SELECT d.*, " +
                "(SELECT COUNT(*) FROM pages p WHERE p.documentId = d.id) AS pageCount, " +
                "(SELECT p2.imagePath FROM pages p2 WHERE p2.documentId = d.id ORDER BY p2.pageOrder ASC, p2.id ASC LIMIT 1) AS coverPath, " +
                "(SELECT p3.rotationDegrees FROM pages p3 WHERE p3.documentId = d.id ORDER BY p3.pageOrder ASC, p3.id ASC LIMIT 1) AS coverRotation, " +
                "(SELECT COUNT(*) FROM pages p4 WHERE p4.documentId = d.id AND (p4.isProcessing = 1 OR p4.pendingInit = 1)) AS processingCount, " +
                "(SELECT MIN(c.syncedVersion) FROM cloud_sync c WHERE c.documentId = d.id) AS cloudVersion " +
                "FROM documents d WHERE 1 = 1"
        )
        val args = ArrayList<Any>()
        if (!category.isNullOrEmpty()) {
            sb.append(" AND d.category = ?")
            args += category
        }
        query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { kw ->
            val like = "%" + kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            sb.append(" AND (d.title LIKE ? ESCAPE '\\' OR d.category LIKE ? ESCAPE '\\' OR d.ocrSummaryText LIKE ? ESCAPE '\\')")
            args += like
            args += like
            args += like
        }
        sb.append(" ORDER BY d.isPinned DESC, ")
        sb.append(
            when (sort) {
                SortMode.UPDATED -> "d.updatedAt DESC"
                SortMode.CREATED -> "d.createdAt DESC"
                SortMode.NAME -> "d.title ASC"
                SortMode.PAGES -> "pageCount DESC, d.updatedAt DESC"
            }
        )
        val flow = docDao.observeList(SimpleSQLiteQuery(sb.toString(), args.toTypedArray()))
        return if (sort == SortMode.NAME) {
            // 中文按拼音排序
            flow.map { list ->
                list.sortedWith { a, b ->
                    if (a.doc.isPinned != b.doc.isPinned) (if (a.doc.isPinned) -1 else 1)
                    else collator.compare(a.doc.title, b.doc.title)
                }
            }
        } else flow
    }

    fun observeDocument(id: Long) = docDao.observe(id)
    fun observePages(docId: Long) = pageDao.observeByDoc(docId)
    fun observePage(id: Long) = pageDao.observe(id)
    fun observeCategories() = categoryDao.observeAll()
    suspend fun getPage(id: Long) = pageDao.get(id)
    suspend fun getPages(docId: Long) = pageDao.getByDoc(docId)
    suspend fun getDocument(id: Long) = docDao.get(id)
    suspend fun listAllDocuments() = docDao.listAll()

    // =====================================================================
    // 文档
    // =====================================================================

    fun defaultTitle(prefix: String): String =
        "$prefix " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date())

    suspend fun createDocument(title: String, category: String = ""): Long =
        docDao.insert(DocumentEntity(title = title, category = category, createdAt = now(), updatedAt = now()))

    suspend fun rename(id: Long, title: String) = docDao.rename(id, title.trim().ifEmpty { "未命名文档" }, now())
    suspend fun setCategory(id: Long, category: String) = docDao.setCategory(id, category, now())
    suspend fun setPinned(id: Long, pinned: Boolean) = docDao.setPinned(id, pinned)

    suspend fun deleteDocument(id: Long) {
        val pages = pageDao.getByDoc(id)
        docDao.delete(id) // 外键级联删除页面记录
        cloudSyncDao.deleteForDoc(id) // 云端副本保留作为备份，只清除本地同步记录
        pages.forEach { deletePageFiles(it) }
    }

    /** 文档最后修改时间变化流（用于触发云同步） */
    fun observeLastUpdate() = docDao.observeLastUpdate()

    private suspend fun touchDocsOfPages(ids: List<Long>) {
        pageDao.getMany(ids).map { it.documentId }.distinct().forEach { docDao.touch(it, now()) }
    }

    // =====================================================================
    // 云同步辅助
    // =====================================================================

    /** 页面是否全部处理完毕（处理中的文档暂不上传） */
    suspend fun isDocumentReady(docId: Long): Boolean {
        val pages = pageDao.getByDoc(docId)
        return pages.isNotEmpty() && pages.none { it.isProcessing || it.pendingInit } && docId !in organizing.value
    }

    /** 生成用于上传的 PDF（缓存目录，上传后删除） */
    suspend fun exportPdfForUpload(docId: Long, quality: com.purescan.pro.utils.PdfQuality): File {
        val pages = pageDao.getByDoc(docId)
        val title = docDao.get(docId)?.title ?: "文档"
        val dir = File(store.exportDir, "upload").apply { mkdirs() }
        val out = File(dir, "doc_$docId.pdf")
        return PdfExportUtils.exportPdf(
            pages.map { PageSource(it.imagePath, it.rotationDegrees) }, out, title,
            PdfExportUtils.Options(quality = quality), { _, _ -> }
        )
    }

    /** 合并文档：source 的所有页追加到 target 末尾，然后删除 source */
    suspend fun mergeDocuments(sourceId: Long, targetId: Long) {
        if (sourceId == targetId) return
        orderMutex.withLock {
            normalizeOrders(sourceId)
            val offset = pageDao.maxOrder(targetId) + 1
            pageDao.moveAll(sourceId, targetId, offset)
            docDao.delete(sourceId)
            normalizeOrders(targetId)
        }
        refreshOcrSummary(targetId)
        docDao.touch(targetId, now())
    }

    // =====================================================================
    // 分类
    // =====================================================================

    suspend fun addCategory(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || n == "全部") return false
        categoryDao.insert(CategoryEntity(n, false, categoryDao.maxOrder() + 1))
        return true
    }

    suspend fun deleteCategory(name: String) {
        categoryDao.delete(name)
        docDao.clearCategory(name)
    }

    // =====================================================================
    // 添加页面
    // =====================================================================

    private suspend fun normalizeOrders(docId: Long) {
        pageDao.applyOrder(pageDao.getByDoc(docId).map { it.id })
    }

    private suspend fun insertPage(
        docId: Long,
        original: File,
        raw: File?,
        insertAt: Int?,
        filter: FilterType,
        scanSim: Boolean,
        ai: Boolean,
        autoCrop: Boolean,
        quad: Quad?,
        pendingInit: Boolean,
        /** 插在这一页（以及它分出来的第二页）后面，优先于 insertAt */
        after: Long? = null,
    ): Long = orderMutex.withLock {
        val afterPage = after?.let { pageDao.get(it) }
        val order = if (afterPage == null && (insertAt == null || insertAt < 0)) {
            pageDao.maxOrder(docId) + 1
        } else {
            normalizeOrders(docId)
            val at = if (afterPage != null) {
                (pageDao.splitChildren(afterPage.id).map { it.pageOrder } + pageDao.get(afterPage.id)!!.pageOrder).max() + 1
            } else insertAt!!.coerceIn(0, pageDao.count(docId))
            pageDao.shiftOrders(docId, at, 1)
            at
        }
        val id = pageDao.insert(
            PageEntity(
                documentId = docId,
                imagePath = original.path,
                originalPath = original.path,
                rawPath = raw?.path,
                pageOrder = order,
                filterType = filter.name,
                aiEnhance = ai,
                scanSim = scanSim,
                autoCrop = autoCrop,
                cropQuad = quad?.encode(),
                pendingInit = pendingInit,
                isProcessing = true,
            )
        )
        docDao.touch(docId, now())
        id
    }

    /** 相机拍摄：原图立即入库（断点续扫），后台裁剪 + 纠偏 + 增强 + 滤镜 */
    /** @param hint 预览里看到的四角：照片里实在认不出纸边时用它兜底 */
    suspend fun addRawPage(
        docId: Long, rawFile: File, insertAt: Int?, autoCrop: Boolean, quad: Quad?, after: Long? = null, hint: Quad? = null,
    ): Long {
        val id = insertPage(
            docId, rawFile, rawFile, insertAt, settings.defaultFilter.value,
            scanSim = false, ai = false, autoCrop = autoCrop, quad = quad, pendingInit = true, after = after
        )
        if (hint != null) hints[id] = hint
        scheduleProcess(id)
        return id
    }

    /**
     * 外部图片批量加入，autoCrop=true 时自动切边、分页。
     */
    suspend fun addUriPages(
        docId: Long,
        uris: List<Uri>,
        insertAt: Int?,
        autoCrop: Boolean,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): List<Long> = withContext(Dispatchers.IO) {
        val ids = ArrayList<Long>()
        var pos = insertAt
        uris.forEachIndexed { i, uri ->
            val f = store.newPageFile(if (autoCrop) "raw" else "orig")
            try {
                BitmapUtils.copyUriToFile(context, uri, f)
                val id = insertPicture(docId, f, pos, autoCrop)
                if (pos != null) pos += 1
                ids += id
                scheduleProcess(id)
            } catch (e: Exception) {
                Log.w(TAG, "导入失败 $uri", e)
                f.delete()
            }
            onProgress?.invoke(i + 1, uris.size)
        }
        ids
    }

    /** 拍的照片：切边拉平去阴影；手机截图、电子图片：原样放进去，一点不动 */
    private suspend fun insertPicture(docId: Long, f: File, insertAt: Int?, autoCrop: Boolean): Long {
        if (DigitalPicture.check(f)) {
            return insertPage(docId, f, null, insertAt, FilterType.ORIGINAL, scanSim = false, ai = false, autoCrop = false, quad = null, pendingInit = false)
        }
        return insertPage(
            docId, f, if (autoCrop) f else null, insertAt, settings.defaultFilter.value,
            scanSim = false, ai = false, autoCrop = autoCrop, quad = null, pendingInit = true
        )
    }

    /** 新建文档并放入一张已生成好的位图（拼页 / 去手写另存） */
    suspend fun createDocumentWithBitmap(title: String, category: String, bitmap: Bitmap, filter: FilterType = FilterType.ORIGINAL): Long =
        withContext(Dispatchers.IO) {
            val docId = createDocument(title, category)
            val f = store.newPageFile("orig")
            BitmapUtils.saveJpeg(bitmap, f, 93)
            val id = insertPage(docId, f, null, null, filter, false, false, false, null, false)
            processPage(id)
            docId
        }

    // =====================================================================
    // 页面处理流水线
    // =====================================================================

    fun scheduleProcess(id: Long) {
        appScope.launch { processPage(id) }
    }

    suspend fun resumePendingWork() {
        pageDao.pending().forEach { scheduleProcess(it.id) }
        // 上次还没来得及识别命名的文档
        docDao.listAll().filter { AutoTitle.isPlaceholder(it.doc.title) && it.pageCount > 0 }
            .forEach { scheduleOrganize(it.doc.id) }
    }

    // =====================================================================
    // 扫完自动整理：识别文字 -> 转正 -> 起名 -> 归类（用户无需任何操作）
    // =====================================================================

    /** 正在自动整理的文档 */
    val organizing = MutableStateFlow<Set<Long>>(emptySet())
    private val organizeJobs = ConcurrentHashMap<Long, Job>()
    private val organizeMutex = Mutex()

    private fun scheduleOrganize(docId: Long) {
        val job = appScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(1200) // 连拍时等最后一页处理完再统一识别
            organizeMutex.withLock {
                val pages = pageDao.getByDoc(docId)
                // 还有页面没处理完：那一页处理完会再次触发
                if (pages.isEmpty() || pages.any { it.isProcessing || it.pendingInit }) return@withLock
                if (pages.none { it.ocrJson == null }) return@withLock
                organizing.update { it + docId }
                try {
                    organize(docId, pages)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "自动整理失败", e)
                } finally {
                    organizing.update { it - docId }
                }
            }
        }
        organizeJobs.put(docId, job)?.cancel()
        job.start()
    }

    private suspend fun organize(docId: Long, pages: List<PageEntity>) {
        val hadCategory = docDao.get(docId)?.category?.isNotEmpty() ?: return
        pages.forEachIndexed { i, p ->
            if (p.ocrJson == null) ocrPage(p.id, autoRotate = true)
            if (i == 0) autoRename(docId)
        }
        // 横着拍的摊开两页：顺时针转 90° 才正，说明照片里靠上的那半其实是右页，换一下顺序
        for (p in pages.filter { it.splitOf != null && it.ocrJson == null }) {
            val a = pageDao.get(p.splitOf!!) ?: continue
            val b = pageDao.get(p.id) ?: continue
            if (a.rotationDegrees == 90 && b.rotationDegrees == 90 && b.pageOrder == a.pageOrder + 1) {
                orderMutex.withLock {
                    pageDao.setOrder(a.id, b.pageOrder)
                    pageDao.setOrder(b.id, a.pageOrder)
                }
            }
        }
        // 归类以标题为准，正文里顺带提到的“合同”“发票”不算
        if (!hadCategory) {
            val guess = guessCategory(docDao.get(docId)?.title ?: return)
            if (guess.isNotEmpty()) docDao.setCategory(docId, guess, now())
        }
    }

    private suspend fun autoRename(docId: Long) {
        val first = pageDao.getByDoc(docId).firstOrNull() ?: return
        val name = AutoTitle.suggest(OcrAndOfficeExportUtils.jsonToLines(first.ocrJson)) ?: return
        // 识别期间用户可能已经自己改了名，只覆盖系统临时名
        val doc = docDao.get(docId) ?: return
        if (!AutoTitle.isPlaceholder(doc.title)) return
        val used = docDao.listAll().filter { it.doc.id != docId }.map { it.doc.title }.toSet()
        var title = name
        var k = 2
        while (title in used) title = "$name (${k++})"
        docDao.rename(docId, title, now())
    }

    private val hints = ConcurrentHashMap<Long, Quad>()
    /** 正在处理（或排队）的页数；大于 0 时后台识字先让路 */
    private val busy = AtomicInteger(0)

    init {
        OcrEngine.yieldWhile = { busy.get() > 0 }
    }

    suspend fun processPage(id: Long) {
        busy.incrementAndGet()
        try {
            processNow(id)
        } finally {
            busy.decrementAndGet()
        }
        pageDao.get(id)?.let { if (it.ocrJson == null) scheduleOrganize(it.documentId) }
    }

    private suspend fun processNow(id: Long) {
        lockFor(id).withLock {
            renderSemaphore.withPermit {
                withContext(Dispatchers.Default) {
                    try {
                        processLocked(id)
                    } catch (oom: OutOfMemoryError) {
                        Log.e(TAG, "内存不足，跳过页面 $id 的处理", oom)
                        System.gc()
                        pageDao.clearProcessing(id)
                    } catch (e: Exception) {
                        Log.e(TAG, "页面 $id 处理失败", e)
                        pageDao.clearProcessing(id)
                    }
                }
            }
        }
    }

    private suspend fun processLocked(id: Long) {
        var page = pageDao.get(id) ?: return
        if (page.pendingInit) {
            val srcPath = page.rawPath ?: page.originalPath
            val src = BitmapUtils.decodeSampled(srcPath)
            if (src == null) {
                pageDao.setInitDone(id, page.originalPath, page.aiEnhance, page.cropQuad)
                pageDao.clearProcessing(id)
                return
            }
            // 手动定的四角优先；否则自动检测，弯曲、折起的纸边也会一起拉直
            val manual = Quad.decode(page.cropQuad)
            val found = if (manual == null && page.autoCrop) DocumentEdgeDetector.detectPages(src) else emptyList()
            val shape = manual?.let { PageFlattener.Shape(it) } ?: found.firstOrNull()
                ?: hints[id]?.takeIf { page.autoCrop }?.let { PageFlattener.Shape(it) }
            hints.remove(id)
            // 摊开的装订本：第二页单独成页，排在这一页后面
            if (found.size > 1) addSplitPage(page, srcPath, src, found[1])
            val quad = shape?.quad
            val cur = DocumentEdgeDetector.flatten(src, shape, straighten = true)
            val changed = cur !== src
            if (changed) src.recycle()
            val ai = page.aiEnhance || (AiEnhanceUtils.analyze(cur).needsEnhance)
            val f = if (changed) store.newPageFile("orig") else null
            val newOriginal = f?.path ?: srcPath
            // 存底图和出成品同时进行，成品直接用内存里的图，不再从文件读一遍
            val ready = try {
                coroutineScope {
                    val saving = async(Dispatchers.IO) { if (f != null) BitmapUtils.saveJpeg(cur, f, 92) }
                    val path = renderFile(page.copy(aiEnhance = ai, originalPath = newOriginal), cur)
                    saving.await()
                    path
                }
            } catch (e: Throwable) {
                if (f != null) safeDelete(f.path)
                throw e
            } finally {
                cur.recycle()
            }
            val before = page
            val old = page.originalPath
            pageDao.setInitDone(id, newOriginal, ai, quad?.encode())
            if (old != newOriginal && old != page.rawPath && old != page.imagePath) safeDelete(old)
            page = pageDao.get(id) ?: run {
                if (newOriginal != srcPath) safeDelete(newOriginal)
                if (ready != newOriginal) safeDelete(ready)
                return
            }
            // 处理期间用户换了滤镜：按新的重新出图
            if (page.filterType == before.filterType && page.scanSim == before.scanSim && page.aiEnhance == ai) {
                finishRender(page, ready)
                return
            }
            if (ready != newOriginal) safeDelete(ready)
        }
        renderLocked(page)
    }

    private suspend fun addSplitPage(first: PageEntity, srcPath: String, src: Bitmap, shape: PageFlattener.Shape) {
        if (pageDao.splitChildren(first.id).isNotEmpty()) return // 上次处理到一半被中断，已经分过了
        val flat = DocumentEdgeDetector.flatten(src, shape, straighten = true)
        val orig = store.newPageFile("orig")
        BitmapUtils.saveJpeg(flat, orig, 92)
        val ai = AiEnhanceUtils.analyze(flat).needsEnhance
        if (flat !== src) flat.recycle()
        val raw = store.newPageFile("raw")
        File(srcPath).copyTo(raw, overwrite = true) // 各留一份原图，删掉其中一页不影响另一页重新裁剪
        val id = orderMutex.withLock {
            val docId = pageDao.get(first.id)?.documentId ?: return
            normalizeOrders(docId)
            val at = (pageDao.get(first.id) ?: return).pageOrder + 1
            pageDao.shiftOrders(docId, at, 1)
            pageDao.insert(
                PageEntity(
                    documentId = docId, imagePath = orig.path, originalPath = orig.path, rawPath = raw.path, pageOrder = at,
                    filterType = first.filterType, scanSim = first.scanSim, aiEnhance = ai, cropQuad = shape.quad.encode(),
                    isProcessing = true, splitOf = first.id,
                )
            )
        }
        scheduleProcess(id)
    }

    /** 重拍：用新照片换掉这一页，位置、滤镜不变；这一页如果和旁边那页来自同一张照片，两页一起换 */
    suspend fun retakePage(pageId: Long, raw: File) {
        val asked = pageDao.get(pageId) ?: run { raw.delete(); return }
        val main = asked.splitOf?.let { pageDao.get(it) } ?: asked
        deletePages(pageDao.splitChildren(main.id).map { it.id })
        lockFor(main.id).withLock {
            val old = pageDao.get(main.id) ?: return
            pageDao.setRetaken(main.id, raw.path)
            docDao.touch(old.documentId, now())
            // imagePath 还在显示，等新图处理好后由渲染步骤删除
            listOf(old.rawPath, old.originalPath).filter { it != old.imagePath }.forEach { safeDelete(it) }
        }
        scheduleProcess(main.id)
    }

    private suspend fun renderLocked(page: PageEntity) {
        val cur = BitmapUtils.decodeSampled(page.originalPath) ?: run {
            pageDao.clearProcessing(page.id)
            return
        }
        val path = try { renderFile(page, cur) } finally { cur.recycle() }
        finishRender(page, path)
    }

    /** 按页面的滤镜设置出成品文件，返回路径；不需要处理时就是底图本身。不回收 base */
    private fun renderFile(page: PageEntity, base: Bitmap): String {
        val filter = FilterType.of(page.filterType)
        if (!page.aiEnhance && filter == FilterType.ORIGINAL && !page.scanSim) return page.originalPath
        var cur = base
        fun next(b: Bitmap) {
            if (b !== cur && cur !== base) cur.recycle()
            cur = b
        }
        // 去底类滤镜自带去阴影和清晰化，再叠加增强只会放大噪点
        if (page.aiEnhance && filter !in setOf(FilterType.RED_STAMP, FilterType.BW)) next(AiEnhanceUtils.enhance(cur))
        next(ImageFilterUtils.apply(cur, filter, trimEdges = !page.scanSim))
        if (page.scanSim) next(ImageFilterUtils.simulateScan(cur, ImageFilterUtils.ScanSimOptions(seed = page.id)))
        val file = store.newPageFile("render")
        BitmapUtils.saveJpeg(cur, file, 90)
        if (cur !== base) cur.recycle()
        return file.path
    }

    private suspend fun finishRender(page: PageEntity, newPath: String) {
        val latest = pageDao.get(page.id)
        if (latest == null) {
            if (newPath != page.originalPath) safeDelete(newPath)
            return
        }
        pageDao.setRendered(page.id, newPath)
        val old = latest.imagePath
        if (old != newPath && old != latest.originalPath && old != latest.rawPath) safeDelete(old)
    }

    private fun safeDelete(path: String?) {
        if (path.isNullOrEmpty()) return
        try {
            val f = File(path)
            if (f.absolutePath.startsWith(store.pagesDir.absolutePath)) f.delete()
        } catch (_: Exception) {
        }
    }

    private fun deletePageFiles(p: PageEntity) {
        setOf(p.imagePath, p.originalPath, p.rawPath).forEach { safeDelete(it) }
    }

    // =====================================================================
    // 页面编辑
    // =====================================================================

    suspend fun rotatePages(ids: List<Long>, delta: Int) {
        if (ids.isEmpty()) return
        pageDao.rotate(ids, delta)
        pageDao.getMany(ids).map { it.documentId }.distinct().forEach { docDao.touch(it, now()) }
    }

    suspend fun reorder(docId: Long, orderedIds: List<Long>) {
        orderMutex.withLock { pageDao.applyOrder(orderedIds) }
        docDao.touch(docId, now())
    }

    suspend fun reverse(docId: Long) {
        orderMutex.withLock {
            pageDao.applyOrder(pageDao.getByDoc(docId).map { it.id }.asReversed().toList())
        }
        docDao.touch(docId, now())
    }

    suspend fun deletePages(ids: List<Long>) {
        if (ids.isEmpty()) return
        val pages = pageDao.getMany(ids)
        orderMutex.withLock {
            pageDao.deleteMany(ids)
            pages.map { it.documentId }.distinct().forEach { normalizeOrders(it) }
        }
        pages.forEach { deletePageFiles(it) }
        pages.map { it.documentId }.distinct().forEach {
            refreshOcrSummary(it)
            docDao.touch(it, now())
        }
    }

    suspend fun setFilter(ids: List<Long>, filter: FilterType) {
        if (ids.isEmpty()) return
        pageDao.setFilter(ids, filter.name)
        touchDocsOfPages(ids)
        ids.forEach { scheduleProcess(it) }
    }

    suspend fun setScanSim(ids: List<Long>, on: Boolean) {
        if (ids.isEmpty()) return
        pageDao.setScanSim(ids, on)
        touchDocsOfPages(ids)
        ids.forEach { scheduleProcess(it) }
    }

    suspend fun setAiEnhance(ids: List<Long>, on: Boolean) {
        if (ids.isEmpty()) return
        pageDao.setAiEnhance(ids, on)
        touchDocsOfPages(ids)
        ids.forEach { scheduleProcess(it) }
    }

    /** 重新裁剪：基于未裁剪原图（若无则基于当前底图） */
    suspend fun recropPage(id: Long, quad: Quad) {
        lockFor(id).withLock {
            val p = pageDao.get(id) ?: return
            val raw = p.rawPath ?: p.originalPath
            pageDao.setRecrop(id, raw, quad.encode())
            docDao.touch(p.documentId, now())
        }
        scheduleProcess(id)
    }

    /**
     * 手动把一页从中间分成两页（自动没分开时用）。按用户看到的左右来分：找得到书缝就沿书缝，找不到就从正中间。
     * 两页都从原始照片重新拉平，不是把成品剪开。
     */
    suspend fun splitPage(id: Long) = withContext(Dispatchers.Default) {
        val p = pageDao.get(id) ?: return@withContext
        if (p.splitOf != null || pageDao.splitChildren(id).isNotEmpty()) return@withContext
        val path = p.rawPath ?: p.originalPath
        val whole = (if (p.rawPath != null) Quad.decode(p.cropQuad) else null) ?: Quad.FULL
        val turn = ((p.rotationDegrees % 360) + 360) % 360
        val small = BitmapUtils.decodeSampled(path, 1280) ?: return@withContext
        val halves = try { DocumentEdgeDetector.cutInTwo(small, whole, turned = turn % 180 != 0) } finally { small.recycle() }
        // 倒着、转过的页：照片里靠后的那半才是用户看到的左页
        val (left, right) = if (turn == 90 || turn == 180) halves.second to halves.first else halves
        val raw = store.newPageFile("raw")
        withContext(Dispatchers.IO) { File(path).copyTo(raw, overwrite = true) }
        lockFor(id).withLock { pageDao.clearOcr(id); pageDao.setRecrop(id, path, left.encode()) }
        val second = orderMutex.withLock {
            normalizeOrders(p.documentId)
            val at = (pageDao.get(id) ?: return@withLock null).pageOrder + 1
            pageDao.shiftOrders(p.documentId, at, 1)
            pageDao.insert(
                PageEntity(
                    documentId = p.documentId, imagePath = raw.path, originalPath = raw.path, rawPath = raw.path, pageOrder = at,
                    rotationDegrees = p.rotationDegrees, filterType = p.filterType, scanSim = p.scanSim, aiEnhance = p.aiEnhance,
                    cropQuad = right.encode(), pendingInit = true, isProcessing = true, splitOf = id,
                )
            )
        }
        docDao.touch(p.documentId, now())
        scheduleProcess(id)
        if (second != null) scheduleProcess(second) else safeDelete(raw.path)
    }

    /** 分错了：把同一张照片分出来的两页合回一页 */
    suspend fun joinPages(id: Long) = withContext(Dispatchers.Default) {
        val asked = pageDao.get(id) ?: return@withContext
        val first = asked.splitOf?.let { pageDao.get(it) } ?: asked
        val second = pageDao.splitChildren(first.id).firstOrNull() ?: return@withContext
        val a = Quad.decode(first.cropQuad)
        val b = Quad.decode(second.cropQuad)
        deletePages(listOf(second.id))
        pageDao.clearOcr(first.id)
        recropPage(first.id, if (a != null && b != null) DocumentEdgeDetector.union(a, b) else Quad.FULL)
    }

    /** 替换底图（去手写结果覆盖当前页） */
    suspend fun replaceOriginal(id: Long, bitmap: Bitmap) {
        withContext(Dispatchers.IO) {
            lockFor(id).withLock {
                val p = pageDao.get(id) ?: return@withLock
                val f = store.newPageFile("orig")
                BitmapUtils.saveJpeg(bitmap, f, 93)
                pageDao.setOriginal(id, f.path)
                docDao.touch(p.documentId, now())
                if (p.originalPath != p.rawPath && p.originalPath != p.imagePath) safeDelete(p.originalPath)
            }
        }
        processPage(id)
    }

    // =====================================================================
    // OCR
    // =====================================================================

    /** @param autoRotate 发现整页文字是横着或倒着的，就自动把页面转正 */
    suspend fun ocrPage(id: Long, force: Boolean = false, autoRotate: Boolean = false): String? = withContext(Dispatchers.Default) {
        val p = pageDao.get(id) ?: return@withContext null
        if (!force && p.ocrJson != null) return@withContext p.ocrText
        val bmp = BitmapUtils.decodeSampled(p.imagePath, 2400) ?: return@withContext null
        var rotated = BitmapUtils.rotateAndRecycle(bmp, p.rotationDegrees)
        val r = try {
            var res = OcrAndOfficeExportUtils.recognize(rotated)
            val turn = res.turn
            if (turn != 0) {
                rotated = BitmapUtils.rotateAndRecycle(rotated, turn)
                res = OcrAndOfficeExportUtils.recognize(rotated)
                // 用户自己转过的页面不再替他转，只用来识别
                if (autoRotate && p.rotationDegrees == 0 && res.turn == 0 && res.lines.isNotEmpty()) {
                    pageDao.rotate(listOf(id), turn)
                    docDao.touch(p.documentId, now())
                }
            }
            res
        } finally {
            rotated.recycle()
        }
        pageDao.setOcr(id, r.text, OcrAndOfficeExportUtils.linesToJson(r.lines))
        refreshOcrSummary(p.documentId)
        r.text
    }

    suspend fun updateOcrText(id: Long, text: String) {
        val p = pageDao.get(id) ?: return
        pageDao.setOcrText(id, text)
        refreshOcrSummary(p.documentId)
    }

    suspend fun refreshOcrSummary(docId: Long) {
        val text = pageDao.getByDoc(docId).mapNotNull { it.ocrText }.joinToString("\n").take(200_000)
        docDao.setOcrSummary(docId, text)
        // 未分类的文档根据标题与识别内容自动归档
        val doc = docDao.get(docId) ?: return
        if (doc.category.isEmpty()) {
            val guess = guessCategory(doc.title).ifEmpty { guessCategory(text.take(3000)) }
            if (guess.isNotEmpty()) docDao.setCategory(docId, guess, now())
        }
    }

    /** 确保所有页面都已 OCR（导出 Word 文字版 / Excel 前调用） */
    suspend fun ensureOcr(docId: Long, onProgress: (Int, Int) -> Unit) {
        val pages = pageDao.getByDoc(docId)
        pages.forEachIndexed { i, p ->
            if (p.ocrJson == null) ocrPage(p.id)
            onProgress(i + 1, pages.size)
        }
    }

    // =====================================================================
    // 导入 Word / Excel / PDF / ZIP / 图片 -> 扫描件
    // =====================================================================

    data class ImportOptions(
        val scanSim: Boolean = true,
        /** true：留红章彩色扫描；false：黑白扫描 */
        val colorScan: Boolean = false,
        val title: String? = null,
    )

    data class ImportResult(val docId: Long, val pages: Int, val skipped: List<String>)

    suspend fun importExternalFiles(
        uris: List<Uri>,
        opts: ImportOptions,
        onProgress: (String, Float?) -> Unit,
    ): ImportResult = withContext(Dispatchers.Default) {
        val work = store.newImportDir()
        try {
            onProgress("正在读取文件…", null)
            val collected = FileImportAndScanSimUtils.collectItems(context, uris, work)
            if (collected.items.isEmpty()) {
                throw IOException("没有可导入的文件（支持 Word .docx / Excel .xlsx / PDF / 图片 / ZIP）\n" + collected.skipped.joinToString("\n"))
            }
            val first = collected.items.first().displayName.substringBeforeLast('.')
            val title = opts.title?.takeIf { it.isNotBlank() }
                ?: if (collected.items.size == 1) first else "$first 等${collected.items.size}个文件"
            val docId = createDocument(title, guessCategory(title))
            // 电脑排出来的页面本来就是白底，再去底只会把图片和底纹的颜色洗掉
            val filter = if (opts.scanSim && !opts.colorScan) FilterType.BW else FilterType.ORIGINAL
            val newIds = ArrayList<Long>()
            val skipped = collected.skipped.toMutableList()

            suspend fun addBitmap(b: Bitmap, look: FilterType = filter) {
                val f = store.newPageFile("orig")
                BitmapUtils.saveJpeg(b, f, 93)
                b.recycle()
                newIds += insertPage(docId, f, null, null, look, opts.scanSim, false, false, null, false)
            }

            val n = collected.items.size
            collected.items.forEachIndexed { idx, item ->
                val label = "(${idx + 1}/$n) ${item.displayName}"
                val frac = idx.toFloat() / n * 0.5f
                try {
                    when (item.kind) {
                        FileImportAndScanSimUtils.Kind.IMAGE -> {
                            onProgress("正在导入图片 $label", frac)
                            val f = store.newPageFile("raw")
                            item.file.copyTo(f, overwrite = true)
                            newIds += insertPicture(docId, f, null, autoCrop = true)
                        }
                        FileImportAndScanSimUtils.Kind.PDF -> {
                            FileImportAndScanSimUtils.renderPdf(item.file) { b, i, total ->
                                onProgress("正在渲染 PDF 第 ${i + 1}/$total 页 $label", frac)
                                // PDF 里装的是别人扫的灰底页面时，照样去底变白
                                addBitmap(b, if (filter == FilterType.ORIGINAL && opts.scanSim && !DigitalPicture.check(b)) FilterType.RED_STAMP else filter)
                            }
                        }
                        FileImportAndScanSimUtils.Kind.DOCX -> {
                            onProgress("正在解析并排版 Word $label", frac)
                            val docs = DocxToHtml.convert(item.file, File(work, "media_$idx"))
                            PagedHtml.render(context, docs, work) { addBitmap(it) }
                            val lost = docs.sumOf { it.lostPictures }
                            if (lost > 0) skipped += "${item.displayName} 里有 $lost 张特殊格式的图没能显示"
                        }
                        FileImportAndScanSimUtils.Kind.XLSX -> {
                            onProgress("正在解析并排版 Excel $label", frac)
                            PagedHtml.render(context, FileImportAndScanSimUtils.xlsxToHtml(item.file), work) { addBitmap(it) }
                        }
                        else -> Unit
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "导入失败 ${item.displayName}", e)
                    skipped += "${item.displayName}（${e.message ?: "解析失败"}）"
                }
            }
            if (newIds.isEmpty()) {
                docDao.delete(docId)
                throw IOException("文件中没有可渲染的页面\n" + skipped.joinToString("\n"))
            }
            newIds.forEachIndexed { i, id ->
                onProgress("正在处理页面 ${i + 1}/${newIds.size}", 0.5f + 0.5f * (i + 1) / newIds.size)
                processPage(id)
            }
            ImportResult(docId, newIds.size, skipped)
        } finally {
            work.deleteRecursively()
        }
    }

    // =====================================================================
    // 导出
    // =====================================================================

    private suspend fun exportBaseName(docId: Long): String =
        BitmapUtils.sanitizeFileName(docDao.get(docId)?.title ?: "文档")

    suspend fun exportPdf(docId: Long, options: PdfExportUtils.Options, onProgress: (Int, Int) -> Unit): File {
        val pages = pageDao.getByDoc(docId)
        val name = exportBaseName(docId)
        val out = store.exportFile("$name.pdf")
        return PdfExportUtils.exportPdf(pages.map { PageSource(it.imagePath, it.rotationDegrees) }, out, name, options, onProgress)
    }

    suspend fun exportWordImages(docId: Long, onProgress: (Int, Int) -> Unit): File = withContext(Dispatchers.IO) {
        val pages = pageDao.getByDoc(docId)
        val out = store.exportFile("${exportBaseName(docId)}（图文版）.docx")
        OcrAndOfficeExportUtils.writeDocxImages(out, pages.size, { i ->
            val p = pages[i]
            BitmapUtils.decodeSampled(p.imagePath, 2200)?.let { BitmapUtils.rotateAndRecycle(it, p.rotationDegrees) }
        }, 85, onProgress)
        out
    }

    suspend fun exportWordText(docId: Long, onProgress: (Int, Int) -> Unit): File = withContext(Dispatchers.IO) {
        ensureOcr(docId, onProgress)
        val pages = pageDao.getByDoc(docId)
        val title = docDao.get(docId)?.title ?: "文档"
        val paras = pages.map { p ->
            val lines = OcrAndOfficeExportUtils.jsonToLines(p.ocrJson)
            val fromLines = OcrAndOfficeExportUtils.paragraphs(lines)
            // 用户手动校对过的文字优先
            val edited = p.ocrText
            if (edited != null && fromLines.joinToString("").replace(Regex("\\s"), "") != edited.replace(Regex("\\s"), "")) {
                edited.split(Regex("\\n{2,}")).ifEmpty { listOf(edited) }
            } else fromLines
        }
        val out = store.exportFile("${exportBaseName(docId)}（文字版）.docx")
        OcrAndOfficeExportUtils.writeDocxText(out, title, paras)
        out
    }

    /** 返回 (xlsx, csv) */
    suspend fun exportExcel(docId: Long, onProgress: (Int, Int) -> Unit): Pair<File, File> = withContext(Dispatchers.IO) {
        ensureOcr(docId, onProgress)
        val pages = pageDao.getByDoc(docId)
        val sheets = pages.mapIndexed { i, p ->
            "第${i + 1}页" to OcrAndOfficeExportUtils.buildTable(OcrAndOfficeExportUtils.jsonToLines(p.ocrJson))
        }
        val base = exportBaseName(docId)
        val xlsx = store.exportFile("$base.xlsx")
        OcrAndOfficeExportUtils.writeXlsx(xlsx, sheets)
        val csvRows = ArrayList<List<String>>()
        sheets.forEachIndexed { i, (_, rows) ->
            if (i > 0) csvRows += listOf("")
            csvRows.addAll(rows)
        }
        val csv = store.exportFile("$base.csv")
        OcrAndOfficeExportUtils.writeCsv(csv, csvRows)
        xlsx to csv
    }

    /** 导出已旋转好的高清 JPEG（用于分享） */
    suspend fun exportImages(docId: Long, onProgress: (Int, Int) -> Unit): List<File> = withContext(Dispatchers.IO) {
        val pages = pageDao.getByDoc(docId)
        val base = exportBaseName(docId)
        val dir = File(store.exportDir, "img_$docId").apply { deleteRecursively(); mkdirs() }
        pages.mapIndexedNotNull { i, p ->
            val b = BitmapUtils.decodeSampled(p.imagePath) ?: return@mapIndexedNotNull null
            val r = BitmapUtils.rotateAndRecycle(b, p.rotationDegrees)
            val f = File(dir, "${base}_${i + 1}.jpg")
            BitmapUtils.saveJpeg(r, f, 92)
            r.recycle()
            onProgress(i + 1, pages.size)
            f
        }
    }

    suspend fun saveImagesToGallery(docId: Long, onProgress: (Int, Int) -> Unit): Int = withContext(Dispatchers.IO) {
        val files = exportImages(docId) { _, _ -> }
        var ok = 0
        files.forEachIndexed { i, f ->
            if (ShareUtils.saveImageToGallery(context, f, "PureScan_${System.currentTimeMillis()}_${i + 1}.jpg")) ok++
            onProgress(i + 1, files.size)
        }
        ok
    }

    // =====================================================================
    // 清理
    // =====================================================================

    suspend fun cleanupTempFiles() = withContext(Dispatchers.IO) {
        val day = 24L * 3600 * 1000
        val t = now()
        store.importRoot.listFiles()?.forEach { it.deleteRecursively() }
        store.exportDir.listFiles()?.forEach { if (t - it.lastModified() > day) it.deleteRecursively() }
        store.mergeDir.listFiles()?.forEach { if (t - it.lastModified() > day) it.delete() }
        // 孤儿页面文件（数据库中已无引用，且超过 1 小时）
        val refs = pageDao.allReferencedPaths().toHashSet()
        store.pagesDir.listFiles()?.forEach { f ->
            if (f.path !in refs && t - f.lastModified() > 3600_000L) f.delete()
        }
    }
}
