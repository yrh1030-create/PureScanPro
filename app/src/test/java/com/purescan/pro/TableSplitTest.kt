package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.OcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 一张表格不能被当成两页切开；两页都是表格的装订本仍要分开 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class TableSplitTest {

    private val words = listOf("路基挖方", "级配碎石", "波形护栏", "排水边沟", "标志标线")

    @Before
    fun setUp() {
        TestCv.load()
        DocumentEdgeDetector.markLoaded()
        OcrEngine.instance = OcrEngine { File("src/main/assets/$it").readBytes() }
    }

    private fun photo(draw: (Canvas) -> Unit): Bitmap {
        val b = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(70, 74, 80))
        draw(c)
        return b
    }

    private fun paper(c: Canvas, x0: Float, x1: Float) =
        c.drawRect(x0, 90f, x1, 1410f, Paint().apply { color = Color.rgb(232, 230, 224) })

    /** @param merged 最后一列从第二行起合并成一格 */
    private fun table(c: Canvas, x0: Float, x1: Float, rows: Int, cols: Int, merged: Boolean = false) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(60, 60, 60); strokeWidth = 3f }
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 40, 40); textSize = 34f; textAlign = Paint.Align.CENTER }
        val top = 260f
        val cw = (x1 - x0) / cols
        val rh = (1310f - top) / rows
        c.drawText("工程量统计表", (x0 + x1) / 2, 190f, t)
        for (r in 0..rows) c.drawLine(x0, top + r * rh, if (merged && r in 2 until rows) x1 - cw else x1, top + r * rh, p)
        for (k in 0..cols) c.drawLine(x0 + k * cw, top, x0 + k * cw, top + rows * rh, p)
        for (r in 0 until rows) for (k in 0 until cols) c.drawText(words[(r * 2 + k) % 5], x0 + (k + 0.5f) * cw, top + (r + 0.55f) * rh, t)
    }

    private fun whole(b: Bitmap, what: String) {
        val pages = DocumentEdgeDetector.detectPages(b)
        assertEquals("$what 被切开了", 1, pages.size)
        val x = pages[0].quad.points.map { it.x }
        assertTrue("$what 少了一块：$x", x.min() < 0.07f && x.max() > 0.93f)
    }

    @Test
    fun oneTableStaysOnePage() {
        for ((rows, cols) in listOf(5 to 2, 6 to 4, 8 to 2, 12 to 6)) whole(photo { paper(it, 80f, 1920f); table(it, 180f, 1820f, rows, cols) }, "$rows 行 $cols 列")
    }

    @Test
    fun mergedColumnStaysOnePage() = whole(photo { paper(it, 80f, 1920f); table(it, 180f, 1820f, 8, 3, merged = true) }, "有合并单元格的表")

    /** 纸撑满画面、看不到纸边时，只能靠文字判断 */
    @Test
    fun tableFillingThePhotoStaysOnePage() = whole(photo { it.drawColor(Color.rgb(232, 230, 224)); table(it, 60f, 1940f, 7, 4) }, "撑满画面的表")

    @Test
    fun boundTablesAreStillTwoPages() {
        val b = photo { c ->
            paper(c, 60f, 1940f)
            table(c, 150f, 900f, 9, 3)
            table(c, 1100f, 1850f, 9, 3)
            // 书缝：往中间逐渐变暗
            val dark = Color.argb(150, 0, 0, 0)
            c.drawRect(920f, 90f, 1080f, 1410f, Paint().apply {
                shader = LinearGradient(920f, 0f, 1080f, 0f, intArrayOf(0, dark, 0), null, Shader.TileMode.CLAMP)
            })
        }
        val pages = DocumentEdgeDetector.detectPages(b)
        assertEquals("装订的两页没有分开", 2, pages.size)
        val seam = pages[0].quad.tr.x
        assertTrue("书缝位置不对：$seam", seam in 0.47f..0.53f)
    }
}
