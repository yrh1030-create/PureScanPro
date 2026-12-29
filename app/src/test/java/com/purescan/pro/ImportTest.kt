package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.purescan.pro.utils.DigitalPicture
import com.purescan.pro.utils.DocumentCleaner
import com.purescan.pro.utils.DocxToHtml
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PixelOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 导入 Word、截图时不能丢内容、不能动颜色。内容都是编的 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImportTest {

    private val ns = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""

    private fun docx(body: String): List<com.purescan.pro.utils.PageHtml> {
        val f = File.createTempFile("word", ".docx")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("word/document.xml", "<?xml version=\"1.0\"?><w:document $ns><w:body>$body</w:body></w:document>")
            put(
                "word/numbering.xml", "<?xml version=\"1.0\"?><w:numbering $ns><w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/>" +
                    "<w:numFmt w:val=\"chineseCountingThousand\"/><w:lvlText w:val=\"第%1条\"/></w:lvl></w:abstractNum><w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num></w:numbering>"
            )
            put("word/footer1.xml", "<?xml version=\"1.0\"?><w:ftr $ns><w:p><w:r><w:t>页脚样例</w:t></w:r></w:p></w:ftr>")
            put(
                "word/_rels/document.xml.rels", "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"r1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer\" Target=\"footer1.xml\"/>" +
                    "<Relationship Id=\"r2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering\" Target=\"numbering.xml\"/></Relationships>"
            )
        }
        return DocxToHtml.convert(f, File(f.parentFile, f.name + "_media")).also { f.delete() }
    }

    private fun plain(html: String) = html.replace(Regex("<[^>]+>"), "")

    @Test
    fun wordKeepsNumbersColoursTablesAndFooter() {
        val item = "<w:p><w:pPr><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"1\"/></w:numPr></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>"
        val pages = docx(
            item.format("工期") + item.format("价款") +
                "<w:p><w:r><w:rPr><w:b/><w:color w:val=\"C00000\"/></w:rPr><w:t>红色粗字</w:t></w:r></w:p>" +
                "<w:tbl><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w=\"5000\" w:type=\"dxa\"/><w:gridSpan w:val=\"2\"/>" +
                "<w:shd w:val=\"clear\" w:fill=\"D9E2F3\"/></w:tcPr><w:p><w:r><w:t>合并的格</w:t></w:r></w:p></w:tc></w:tr></w:tbl>" +
                "<w:sectPr><w:footerReference w:type=\"default\" r:id=\"r1\"/><w:pgSz w:w=\"16838\" w:h=\"11906\" w:orient=\"landscape\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"720\" w:footer=\"720\"/></w:sectPr>"
        )
        assertEquals(1, pages.size)
        val p = pages[0]
        assertTrue("横向页", p.width > p.height)
        val text = plain(p.body)
        listOf("第一条", "工期", "第二条", "价款", "红色粗字", "合并的格").forEach { assertTrue("缺 $it：$text", it in text) }
        assertTrue("colspan=\"2\"" in p.body)
        val all = p.html()
        assertTrue("C00000" in all.uppercase() && "D9E2F3" in all.uppercase())
        assertTrue("页脚", p.edges.values.any { "页脚样例" in plain(it) })
    }

    private fun page(w: Int, h: Int, back: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(back)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 36f }
        for (i in 0 until h / 90 - 1) c.drawText("Sample line $i of a page 0123456789", 60f, 100f + i * 90, p)
    }

    @Test
    fun screenshotsAreLeftAlonePhotosAreNot() {
        assertTrue(DigitalPicture.check(page(1080, 2340, Color.WHITE)))
        assertTrue(DigitalPicture.check(page(1080, 2340, Color.rgb(24, 26, 30))))
        val shot = page(1500, 2000, Color.rgb(228, 226, 220))
        val px = PixelOps.pixelsOf(shot)
        val r = java.util.Random(5)
        for (i in px.indices) {
            val d = (r.nextGaussian() * 4).toInt() - (i % 1500) / 60
            px[i] = PixelOps.argb(PixelOps.clamp(PixelOps.red(px[i]) + d), PixelOps.clamp(PixelOps.green(px[i]) + d), PixelOps.clamp(PixelOps.blue(px[i]) + d))
        }
        assertFalse(DigitalPicture.check(PixelOps.bitmapOf(px, 1500, 2000)))
    }

    @Test
    fun scanLookKeepsPaperWhiteAndStraight() {
        val src = page(800, 1100, Color.WHITE)
        val a = PixelOps.pixelsOf(src)
        val b = PixelOps.pixelsOf(ImageFilterUtils.simulateScan(src, ImageFilterUtils.ScanSimOptions(3)))
        for (i in a.indices) {
            if (a[i] == Color.WHITE) assertEquals(Color.WHITE, b[i])
            else assertTrue(kotlin.math.abs(PixelOps.lumOf(a[i]) - PixelOps.lumOf(b[i])) <= 27)
        }
    }

    /** 手指按在表格下边：旁边的字和表格线不能跟着一起被擦掉 */
    @Test
    fun fingerDoesNotWipeTheTableNextToIt() {
        val w = 1654
        val h = 2339
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(205, 202, 194))
        val line = Paint().apply { color = Color.rgb(45, 45, 45); strokeWidth = 3f }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 40); textSize = 34f }
        for (r in 0..36) c.drawLine(200f, 300f + r * 50, 1450f, 300f + r * 50, line)
        for (x in intArrayOf(200, 420, 800, 1100, 1450)) c.drawLine(x.toFloat(), 300f, x.toFloat(), 2100f, line)
        for (r in 0 until 36) for (x in intArrayOf(220, 440, 820, 1120)) c.drawText("ITEM ${r + 10}", x.toFloat(), 337f + r * 50, ink)
        c.drawOval(470f, 2115f, 690f, 2900f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(206, 150, 126) })
        val r = DocumentCleaner.clean(PageFlattener.Image(PixelOps.pixelsOf(b), w, h), DocumentCleaner.Mode.COLOR)
        fun dark(row: Int, x: Int): Int { var n = 0; for (y in 304 + row * 50 until 346 + row * 50) for (i in x until x + 150) if (PixelOps.lumOf(r.px[y * w + i]) < 128) n++; return n }
        for (x in intArrayOf(220, 440, 820, 1120)) {
            val usual = dark(10, x)
            assertTrue(usual > 300)
            for (row in 30 until 36) assertTrue("第 $row 行 x=$x 的字少了：${dark(row, x)} / $usual", dark(row, x) > usual * 0.7)
        }
        var skin = 0
        for (y in 2200 until h) for (i in 540 until 620) if (PixelOps.lumOf(r.px[y * w + i]) < 230) skin++
        assertTrue("手指没擦干净 $skin", skin < 200)
    }

    /** 装订侧的暗影里，行首单独一个逗号也不能擦掉 */
    @Test
    fun commaInTheShadowStays() {
        val w = 1654
        val h = 2339
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(210, 208, 202))
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 35, 35); textSize = 42f }
        for (r in 0 until 30) {
            c.drawText("Contract line number ${r + 10} goes on until here", 200f, 200f + r * 68, ink)
            if (r % 5 == 2) c.drawText(",", 165f, 200f + r * 68, ink)
        }
        val px = PixelOps.pixelsOf(b)
        for (y in 0 until h) for (x in 0 until 420) {
            val k = 1f - 0.6f * (1 - x / 420f) * (1 - x / 420f)
            val p = px[y * w + x]
            px[y * w + x] = PixelOps.argb((PixelOps.red(p) * k).toInt(), (PixelOps.green(p) * k).toInt(), (PixelOps.blue(p) * k).toInt())
        }
        val r = DocumentCleaner.clean(PageFlattener.Image(px, w, h), DocumentCleaner.Mode.COLOR)
        for (row in 2 until 30 step 5) {
            var n = 0
            for (y in 190 + row * 68 until 216 + row * 68) for (x in 163 until 185) if (PixelOps.lumOf(r.px[y * w + x]) < 140) n++
            assertTrue("第 $row 行的逗号没了", n > 12)
        }
    }

    /** 扶正歪字时会问到成品左右边以外的位置，不能越界 */
    @Test
    fun modelPlanAnswersOutsideThePage() {
        val b = page(1240, 1754, Color.rgb(222, 220, 212))
        val img = PageFlattener.Image(PixelOps.pixelsOf(b), b.width, b.height)
        val model = com.purescan.pro.utils.UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
        val plan = PageFlattener.modelPlan(img, PageFlattener.shrink(img, 2), PageFlattener.Shape(com.purescan.pro.utils.Quad.FULL), 2000, model)
        org.junit.Assume.assumeTrue(plan != null)
        val a = FloatArray(2)
        val c = FloatArray(2)
        plan!!.map.map(0f, plan.h / 2f, a)
        plan.map.map(-plan.w * 0.1f, plan.h / 2f, c)
        assertTrue(c[0] < a[0])
        plan.map.map(plan.w * 1.1f, plan.h * 1.1f, c)
        assertTrue(c[0] > a[0])
    }
}
