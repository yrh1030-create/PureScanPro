package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.purescan.pro.scanner.AutoCaptureDetector
import com.purescan.pro.scanner.AutoCaptureDetector.State
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.PdfExportUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 电脑上没有系统的 WorkManager 自动初始化，这里手动提供配置 */
class TestApp : PureScanApp(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration get() = androidx.work.Configuration.Builder().build()
}

/** 不经过界面，直接走一遍 拍照入库 -> 拉平 -> 滤镜 -> 导出 PDF，以及自动拍判断 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class PipelineTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        val d = System.getProperty("scan.samples")?.let { File(it) }
        assumeTrue(d != null && d.isDirectory)
        dir = d!!
        nu.pattern.OpenCV.loadLocally()
        DocumentEdgeDetector.markLoaded()
    }

    @Test
    fun scanToPdf() = runBlocking<Unit> {
        val repo = ApplicationProvider.getApplicationContext<PureScanApp>().container.repository
        val id = repo.createDocument(repo.defaultTitle("扫描文档"))
        for (n in listOf("02_book_stack", "08_white_desk")) {
            val raw = repo.store.newPageFile("raw")
            File(dir, "$n.jpg").copyTo(raw)
            repo.addRawPage(id, raw, null, autoCrop = true, quad = null)
        }
        withTimeout(60_000) { while (!repo.isDocumentReady(id)) delay(100) }
        val pages = repo.getPages(id)
        assertEquals(2, pages.size)
        pages.forEachIndexed { i, p ->
            assertTrue("应已自动裁切", p.cropQuad != null && p.originalPath != p.rawPath)
            File(p.imagePath).copyTo(File(dir, "pipeline_$i.jpg"), overwrite = true)
        }
        val pdf = repo.exportPdf(id, PdfExportUtils.Options()) { _, _ -> }
        pdf.copyTo(File(dir, "pipeline.pdf"), overwrite = true)
        assertTrue(pdf.length() > 50_000)
        // 倒序、旋转、合并后页数不丢
        repo.reverse(id)
        assertEquals(pages.map { it.id }.asReversed(), repo.getPages(id).map { it.id })
        val other = repo.createDocument("另一份")
        repo.mergeDocuments(id, other)
        assertEquals(2, repo.getPages(other).size)
    }

    private fun withModel() {
        DocumentEdgeDetector.model = com.purescan.pro.utils.UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
    }

    /** 摊开的合同拍一张得到两页；重拍换掉这两页，不会多出来 */
    @Test
    fun spreadBecomesTwoPagesAndRetakeReplacesThem() = runBlocking<Unit> {
        withModel()
        val repo = ApplicationProvider.getApplicationContext<PureScanApp>().container.repository
        val id = repo.createDocument("合同")
        suspend fun shoot(n: String) = repo.store.newPageFile("raw").also { File(dir, "$n.jpg").copyTo(it) }
        suspend fun ready() = withTimeout(120_000) { while (!repo.isDocumentReady(id)) delay(100) }
        val first = repo.addRawPage(id, shoot("41_spread"), null, autoCrop = true, quad = null)
        val next = repo.addRawPage(id, shoot("10_flat_easy"), null, autoCrop = true, quad = null)
        ready()
        var p = repo.getPages(id)
        assertEquals(3, p.size)
        assertEquals("第二页紧跟在第一页后面", listOf(first, first, next), p.map { it.splitOf ?: it.id })
        assertTrue(p.all { File(it.imagePath).exists() && File(it.originalPath).exists() })
        // 从第二页点重拍，换成一张单页
        val gone = p.map { it.imagePath }
        repo.retakePage(p[1].id, shoot("21_keyboard"))
        ready()
        p = repo.getPages(id)
        assertEquals(listOf(first, next), p.map { it.id })
        assertTrue(p.all { File(it.imagePath).exists() && File(it.originalPath).exists() })
        assertTrue("旧图已清理", !File(gone[0]).exists() && !File(gone[1]).exists())
        // 再重拍成摊开的两页
        repo.retakePage(first, shoot("41_spread"))
        ready()
        assertEquals(listOf(first, first, next), repo.getPages(id).map { it.splitOf ?: it.id })
        File(repo.getPages(id)[0].imagePath).copyTo(File(dir, "pipeline_2.jpg"), overwrite = true)
    }

    /** 自动没分开时手动分成两页，分错了能合回去；转过方向的页，左右按看到的算 */
    @Test
    fun splitByHandAndJoinBack() = runBlocking<Unit> {
        val repo = ApplicationProvider.getApplicationContext<PureScanApp>().container.repository
        val id = repo.createDocument("书")
        suspend fun ready() = withTimeout(120_000) { while (!repo.isDocumentReady(id)) delay(100) }
        // 横着的一张当作没分开的两页
        val raw = repo.store.newPageFile("raw").also { File(dir, "41_spread.jpg").copyTo(it) }
        val page = repo.addRawPage(id, raw, null, autoCrop = false, quad = com.purescan.pro.utils.Quad.FULL)
        ready()
        repo.splitPage(page)
        ready()
        var p = repo.getPages(id)
        assertEquals(listOf(page, page), p.map { it.splitOf ?: it.id })
        fun midX(q: String?) = com.purescan.pro.utils.Quad.decode(q)!!.points.map { it.x }.average()
        assertTrue("左页在前", midX(p[0].cropQuad) < 0.5 && midX(p[1].cropQuad) > 0.5)
        assertTrue(p.all { File(it.imagePath).exists() && File(it.rawPath!!).exists() } && p[0].rawPath != p[1].rawPath)
        repo.joinPages(p[1].id)
        ready()
        p = repo.getPages(id)
        assertEquals(listOf(page), p.map { it.id })
        assertTrue("合回整张", com.purescan.pro.utils.Quad.decode(p[0].cropQuad)!!.isFull(0.02f))
        // 倒着看的页：照片里右边那半是左页
        repo.rotatePages(listOf(page), 180)
        repo.splitPage(page)
        ready()
        p = repo.getPages(id)
        assertTrue(midX(p[0].cropQuad) > 0.5 && p.all { it.rotationDegrees == 180 })
    }

    /** 从旧版升级：老数据库里的文档和页面必须原样保留 */
    @Test
    fun upgradeKeepsOldDocuments() = runBlocking<Unit> {
        val ctx = ApplicationProvider.getApplicationContext<PureScanApp>()
        val now = com.purescan.pro.data.AppDatabase.build(ctx, "now.db")
        now.openHelper.writableDatabase // 先建出当前版本，拿到建表语句
        val sql = ArrayList<String>()
        now.openHelper.readableDatabase.query("SELECT sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%'")
            .use { c -> while (c.moveToNext()) sql += c.getString(0) }
        now.close()
        val old = ctx.getDatabasePath("old.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(old, null).use { db ->
            sql.forEach { db.execSQL(it.replace(Regex(",\\s*`splitOf` INTEGER"), "").replace(Regex(",\\s*splitOf INTEGER"), "")) }
            assertTrue(db.rawQuery("SELECT * FROM pages", null).use { "splitOf" !in it.columnNames })
            db.execSQL("INSERT INTO documents VALUES(7,'旧合同','合同',0,'',1,1)")
            db.execSQL("INSERT INTO pages(id,documentId,imagePath,originalPath,pageOrder,rotationDegrees,filterType,aiEnhance,scanSim,autoCrop,pendingInit,isProcessing,createdAt) VALUES(9,7,'a','b',0,90,'BW',0,0,0,0,0,1)")
            db.version = 2
        }
        val db = com.purescan.pro.data.AppDatabase.build(ctx, "old.db")
        assertEquals("旧合同", db.documentDao().get(7)?.title)
        val page = db.pageDao().get(9)!!
        assertEquals(90, page.rotationDegrees)
        assertEquals(null, page.splitOf)
        db.close()
    }

    @Test
    fun autoCaptureFiresOncePerPage() {
        fun load(n: String) = BitmapFactory.decodeFile(File(dir, "$n.jpg").path, BitmapFactory.Options().apply { inSampleSize = 4 })
        val a = load("10_flat_easy")
        val b = load("07_curl_table")
        val rnd = java.util.Random(3)
        // 手持抖动：每帧随机移动几个像素
        fun shake(src: Bitmap) = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(src, rnd.nextFloat() * 5 - 2.5f, rnd.nextFloat() * 5 - 2.5f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val det = AutoCaptureDetector()
        // 相似度统计：同一页应明显高于不同页；同一张表填了不同内容介于两者之间
        fun filled(src: Bitmap, seed: Long) = src.copy(Bitmap.Config.ARGB_8888, true).also { bmp ->
            val r = java.util.Random(seed)
            val q = DocumentEdgeDetector.detect(src)!!
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222222.toInt(); strokeWidth = 1.6f }
            repeat(12) {
                val x = (q.tl.x + (q.tr.x - q.tl.x) * (0.2f + 0.6f * r.nextFloat())) * src.width
                val y = (q.tl.y + (q.bl.y - q.tl.y) * (0.2f + 0.7f * r.nextFloat())) * src.height
                repeat(14) { c.drawLine(x + r.nextFloat() * 60, y + r.nextFloat() * 12, x + r.nextFloat() * 60, y + r.nextFloat() * 12, p) }
            }
        }
        fun sims(x: Bitmap, y: Bitmap) = (0 until 12).mapNotNull {
            val f = shake(x); val g = shake(y)
            val qf = DocumentEdgeDetector.detect(f); val qg = DocumentEdgeDetector.detect(g)
            if (qf == null || qg == null) null else det.similarity(f, qf, g, qg)
        }.sorted()
        val c2 = load("02_book_stack")
        File(dir, "sim.txt").writeText(listOf(
            "同一页(合同)" to sims(a, a), "同一页(表)" to sims(b, b), "合同-表" to sims(a, b), "合同-另一张合同" to sims(a, c2),
            "合同-纪要" to sims(a, load("01_flat_tilt")), "同一张表填不同字" to sims(filled(b, 1), filled(b, 2))
        ).joinToString("\n") { (k, v) -> "$k: " + v.joinToString(" ") { "%.2f".format(it) } })
        fun run(src: Bitmap, frames: Int) = (0 until frames).map { val f = shake(src); det.feed(f, DocumentEdgeDetector.detect(f)) }
        val first = run(a, 25)
        assertEquals("同一页只拍一次 $first", 1, first.count { it == State.FIRE })
        repeat(4) { det.feed(a, null) } // 手挡住、翻页
        val again = run(a, 25)
        assertEquals("没翻过去还是同一页，不重复拍 $again", 0, again.count { it == State.FIRE })
        repeat(4) { det.feed(a, null) }
        val second = run(b, 25)
        assertEquals("新的一页自动拍 $second", 1, second.count { it == State.FIRE })
    }
}
