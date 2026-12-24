package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.purescan.pro.utils.AutoTitle
import com.purescan.pro.utils.DocumentCleaner
import com.purescan.pro.utils.OcrAndOfficeExportUtils
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PixelOps
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 对一个目录里的图片做去底和识别，结果写回去供查看：-Dscan.real=目录 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RealScanTest {
    @Test
    fun cleanAndRead() {
        val dir = System.getProperty("scan.real")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        OcrEngine.instance = OcrEngine { File("src/main/assets/$it").readBytes() }
        val log = StringBuilder()
        dir!!.listFiles { f -> f.name.matches(Regex("[^_]+\\.(jpg|png)")) }!!.sorted().forEach { f ->
            val b = BitmapFactory.decodeFile(f.path)
            val t0 = System.nanoTime()
            val r = DocumentCleaner.clean(PageFlattener.Image(PixelOps.pixelsOf(b), b.width, b.height), DocumentCleaner.Mode.COLOR)
            val t1 = System.nanoTime()
            val out = PixelOps.bitmapOf(r.px, r.w, r.h)
            File(dir, f.nameWithoutExtension + "_clean.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val t2 = System.nanoTime()
            val o = OcrAndOfficeExportUtils.recognize(out)
            val t3 = System.nanoTime()
            log.append("=== ${f.name} 去底${(t1 - t0) / 1000000}ms 识别${(t3 - t2) / 1000000}ms 方向${o.turn} 标题=${AutoTitle.suggest(o.lines)}\n${o.text}\n")
        }
        File(dir, "ocr.txt").writeText(log.toString())
    }
}
