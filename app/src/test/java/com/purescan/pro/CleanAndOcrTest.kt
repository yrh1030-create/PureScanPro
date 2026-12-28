package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.purescan.pro.utils.AutoTitle
import com.purescan.pro.utils.DocumentCleaner
import com.purescan.pro.utils.OcrAndOfficeExportUtils
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PixelOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random
import kotlin.math.exp

/** 去阴影、清边和文字识别，用虚构内容的页面检查 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CleanAndOcrTest {

    private val w = 1200
    private val h = 1700
    private val body = listOf(
        "甲方：某某测试单位（以下简称甲方）", "乙方：示例建筑有限公司（以下简称乙方）",
        "一、工程概况", "工程名称：样例道路维修工程，工期为30日历天。", "联系电话：13800000000", "双方签字盖章后立即生效。"
    )

    @Before
    fun setUp() {
        OcrEngine.instance = OcrEngine { File("src/main/assets/$it").readBytes() }
    }

    private fun page(stamp: Boolean): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(35, 35, 35); textAlign = Paint.Align.CENTER; textSize = 58f }
        c.drawText("样例道路维修工程施工合同", w / 2f, 260f, p)
        p.textAlign = Paint.Align.LEFT
        p.textSize = 34f
        body.forEachIndexed { i, t -> c.drawText(t, 190f, 420f + i * 90f, p) }
        if (stamp) {
            p.color = Color.rgb(215, 45, 45)
            p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY) // 印泥是半透明的
            p.style = Paint.Style.STROKE
            p.strokeWidth = 8f
            c.drawCircle(1090f, 1200f, 90f, p)
            c.drawCircle(470f, 770f, 100f, p)
        }
        return b
    }

    /** 左侧装订凹槽的渐变阴影、订书钉、左下黑角，加上噪点 */
    private fun photo(src: Bitmap): Bitmap {
        val px = PixelOps.pixelsOf(src)
        val rnd = Random(7)
        for (y in 0 until h) for (x in 0 until w) {
            val d = (x - 45) / 38.0
            var k = 0.86 - 0.42 * exp(-d * d) - 0.12 * y / h
            if (x in 40..45 && y in 500..580) k = 0.15
            if (x + (h - y) < 90) k = 0.1
            val n = rnd.nextGaussian() * 6
            val c = px[y * w + x]
            fun f(v: Int) = PixelOps.clamp((v * k + n).toInt())
            px[y * w + x] = PixelOps.argb(f(PixelOps.red(c)), f(PixelOps.green(c)), f(PixelOps.blue(c)))
        }
        return PixelOps.bitmapOf(px, w, h)
    }

    private fun clean(b: Bitmap) =
        DocumentCleaner.clean(PageFlattener.Image(PixelOps.pixelsOf(b), b.width, b.height), DocumentCleaner.Mode.COLOR)

    @Test
    fun shadowsStaplesAndCornersDisappearButStampStays() {
        val r = clean(photo(page(stamp = true)))
        fun dirty(x0: Int, x1: Int, y0: Int, y1: Int): Int {
            var n = 0
            for (y in y0 until y1) for (x in x0 until x1) if (PixelOps.lumOf(r.px[y * w + x]) < 245) n++
            return n
        }
        assertTrue("左侧灰边没清干净：${dirty(0, 150, 0, h)}", dirty(0, 150, 0, h) < 60)
        assertTrue("空白处有麻点：${dirty(200, 1000, 1350, 1650)}", dirty(200, 1000, 1350, 1650) < 20)
        val red = r.px.count { PixelOps.red(it) - PixelOps.green(it) > 80 }
        val expect = 2 * Math.PI * (90 + 100) * 8
        assertTrue("印章丢了：$red / $expect", red > expect * 0.75)
    }

    @Test
    fun readsTextUnderStampAndNamesTheDocument() {
        val r = clean(photo(page(stamp = true)))
        val o = OcrAndOfficeExportUtils.recognize(PixelOps.bitmapOf(r.px, r.w, r.h))
        assertEquals(0, o.turn)
        assertEquals("样例道路维修工程施工合同", AutoTitle.suggest(o.lines))
        assertTrue(o.text, o.text.contains("13800000000"))
        assertTrue(o.text, o.text.contains("示例建筑有限公司"))
    }

    /** 单独一个淡淡的“一”、句号不能当成麻点擦掉 */
    @Test
    fun faintStrokesNextToTextSurvive() {
        val b = page(stamp = false)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f }
        p.color = Color.rgb(60, 60, 60)
        c.drawText("进入下", 190f, 1100f, p)
        c.drawText("道工序", 310f, 1100f, p)
        p.color = Color.rgb(205, 205, 205)
        c.drawRect(284f, 1088f, 306f, 1091f, p)
        val r = clean(photo(b))
        val left = (280 until 310).count { x -> (1084 until 1095).any { y -> PixelOps.lumOf(r.px[y * w + x]) < 235 } }
        assertTrue("淡的一字只剩 $left 列", left >= 16)
    }

    @Test
    fun findsWhichWayIsUp() {
        val src = page(stamp = false)
        for (shot in listOf(90, 180, 270)) {
            val m = android.graphics.Matrix().apply { postRotate(shot.toFloat()) }
            val t = Bitmap.createBitmap(src, 0, 0, w, h, m, true)
            assertEquals("转了 $shot 度", 360 - shot, OcrAndOfficeExportUtils.recognize(t).turn)
        }
    }

    /** 照片里印刷字常常发灰，去手写时不能当成铅笔擦掉；蓝笔要擦干净 */
    @Test
    fun removingPenKeepsGreyPrint() {
        val b = android.graphics.Bitmap.createBitmap(800, 600, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.WHITE) }
        val p = android.graphics.Paint()
        p.color = android.graphics.Color.rgb(135, 135, 135)
        for (y in 50 until 300 step 40) for (x in 50 until 740 step 24) c.drawRect(x.toFloat(), y.toFloat(), x + 14f, y + 3f, p)
        p.color = android.graphics.Color.rgb(40, 70, 190)
        for (x in 60 until 700 step 60) c.drawRect(x.toFloat(), 400f, x + 40f, 405f, p)
        fun count(m: android.graphics.Bitmap, from: Int, to: Int) =
            (from until to).sumOf { y -> (0 until m.width).count { x -> android.graphics.Color.green(m.getPixel(x, y)) < 200 } }
        val out = com.purescan.pro.utils.HandwritingRemovalUtils.removeColoredInk(b, com.purescan.pro.utils.HandwritingRemovalUtils.ColorOptions()).cleaned
        org.junit.Assert.assertTrue("印刷字要留着", count(out, 0, 350) > count(b, 0, 350) * 0.95)
        org.junit.Assert.assertEquals("蓝笔要擦掉", 0, count(out, 350, 600))
    }
}
