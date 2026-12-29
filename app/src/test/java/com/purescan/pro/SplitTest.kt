package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.ImageFilterUtils
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.PageDetector
import com.purescan.pro.utils.TextLayout
import com.purescan.pro.utils.UvDocModel
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 难分的照片：-Dscan.split=目录。文件名开头 40/41 是摊开的书，42 是不该切开的单张。分两半同时跑 */
class SplitTestA : SplitTestBase(0)
class SplitTestB : SplitTestBase(1)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
abstract class SplitTestBase(private val part: Int) {
    private val expected = mapOf("401" to 1, "411" to 1, "412" to 2, "413" to 2, "414" to 1, "416" to 1, "415" to 1, "417" to 1, "41_" to 2, "42_" to 2, "45_" to 2, "621" to 2, "622" to 2, "623" to 2, "624" to 2, "625" to 2, "626" to 2)

    @Test
    fun splitsOnlyRealSpreads() {
        val dir = System.getProperty("scan.split")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        TestCv.load()
        DocumentEdgeDetector.markLoaded()
        DocumentEdgeDetector.model = UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
        OcrEngine.instance = OcrEngine { File("src/main/assets/$it").readBytes() }
        val log = StringBuilder()
        val got = sortedMapOf<String, Int>()
        val want = sortedMapOf<String, Int>()
        for (f in dir!!.listFiles { f -> f.name.endsWith(".jpg") && f.name.startsWith(System.getProperty("scan.only") ?: "4") && !f.name.contains("_out") }!!.sorted().filterIndexed { i, _ -> i % 2 == part }) {
            val name = f.nameWithoutExtension
            log.append("== $name\n")
            PageDetector.trace = { if ("候选" !in it && "面积" !in it) log.append("  边: $it\n") }
            DocumentEdgeDetector.trace = { log.append("  $it\n") }
            TextLayout.trace = { log.append("  字: $it\n") }
            com.purescan.pro.utils.TableLines.trace = { log.append("  线: $it\n") }
            val bmp = BitmapFactory.decodeFile(f.path)
            val t = System.nanoTime()
            val pages = DocumentEdgeDetector.detectPages(bmp)
            log.append("  ${pages.size} 页 ${(System.nanoTime() - t) / 1000000}ms " + pages.joinToString(" | ") { s -> s.quad.points.joinToString(" ") { "%.2f,%.2f".format(it.x, it.y) } } + "\n")
            val t2 = System.nanoTime()
            // 目录里放一个 detect-only 文件：只看分页，不出图，快很多
            if (!File(dir, "detect-only").exists()) pages.ifEmpty { listOf(null) }.forEachIndexed { i, s ->
                val flat = DocumentEdgeDetector.flatten(bmp, s, true)
                val out = ImageFilterUtils.apply(flat, FilterType.RED_STAMP)
                val k = 900f / maxOf(out.width, out.height)
                Bitmap.createScaledBitmap(out, (out.width * k).toInt(), (out.height * k).toInt(), true)
                    .let { b -> File(dir, "${name}_out$i.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) } }
            }
            log.append("  出图 ${(System.nanoTime() - t2) / 1000000}ms\n")
            got[name] = pages.size
            want[name] = expected[name.take(3)] ?: 1
        }
        PageDetector.trace = null
        TextLayout.trace = null
        com.purescan.pro.utils.TableLines.trace = null
        File(dir, "log$part.txt").writeText(log.toString())
        assertEquals(want, got)
    }
}
