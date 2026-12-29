package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.purescan.pro.utils.DigitalPicture
import com.purescan.pro.utils.DocumentCleaner
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.OcrAndOfficeExportUtils
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PixelOps
import com.purescan.pro.utils.UvDocModel
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 目录里的照片走一遍完整处理，成品和识别结果写进 out：-Dscan.pics=目录 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PicturesTest {
    @Test
    fun wholeWay() {
        val dir = System.getProperty("scan.pics")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        nu.pattern.OpenCV.loadLocally()
        DocumentEdgeDetector::class.java.declaredMethods.first { it.name.startsWith("markLoaded") }.invoke(DocumentEdgeDetector)
        DocumentEdgeDetector.model = UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
        OcrEngine.instance = OcrEngine { File("src/main/assets/$it").readBytes() }
        val out = File(dir, "out").apply { mkdirs() }
        val log = StringBuilder()
        dir!!.listFiles { f -> f.extension in setOf("jpg", "png") }!!.sorted().forEach { f ->
            val b = BitmapFactory.decodeFile(f.path)
            val s = DigitalPicture.plainShare(b)
            log.append("=== ${f.name} 电子图=${DigitalPicture.check(f)} 底色${"%.2f".format(s)}\n")
            if (DigitalPicture.check(f)) return@forEach
            DocumentEdgeDetector.trace = { log.append("  $it\n") }
            DocumentEdgeDetector.detectPages(b).ifEmpty { listOf(null) }.forEachIndexed { i, shape ->
                val t0 = System.nanoTime()
                val flat = DocumentEdgeDetector.flatten(b, shape, straighten = true)
                val t1 = System.nanoTime()
                File(out, "${f.nameWithoutExtension}_flat$i.jpg").outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                val r = DocumentCleaner.clean(PageFlattener.Image(PixelOps.pixelsOf(flat), flat.width, flat.height), DocumentCleaner.Mode.COLOR)
                val t2 = System.nanoTime()
                val page = PixelOps.bitmapOf(r.px, r.w, r.h)
                File(out, "${f.nameWithoutExtension}_$i.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
                log.append("  拉平${(t1 - t0) / 1000000}ms 去底${(t2 - t1) / 1000000}ms ${r.w}x${r.h}\n${OcrAndOfficeExportUtils.recognize(page).text}\n")
            }
        }
        File(out, "log.txt").writeText(log.toString())
    }
}
