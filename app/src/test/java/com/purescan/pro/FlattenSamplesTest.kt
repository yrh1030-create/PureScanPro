package com.purescan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.PageDetector
import com.purescan.pro.utils.PageFlattener
import com.purescan.pro.utils.PixelOps
import com.purescan.pro.utils.UvDocModel
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

/** 用一批模拟照片检验拉平效果：-Dscan.samples=目录，结果写回同一目录供查看。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FlattenSamplesTest {

    @Test
    fun flattenSamples() {
        val dir = System.getProperty("scan.samples")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        nu.pattern.OpenCV.loadLocally()
        DocumentEdgeDetector.model = UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
        val only = System.getProperty("scan.only") ?: ""
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        if (only.isNotEmpty()) PageDetector.trace = { log += "  $it" }
        val pool = Executors.newFixedThreadPool(4)
        dir!!.listFiles { f -> f.name.endsWith(".jpg") && f.name[0].isDigit() && f.name.startsWith(only) }!!.sorted().forEach { f ->
            pool.submit {
                try {
                    val bmp = BitmapFactory.decodeFile(f.path)
                    val s = PageDetector.WORK_SIDE.toFloat() / max(bmp.width, bmp.height)
                    val w = (bmp.width * s).toInt()
                    val h = (bmp.height * s).toInt()
                    val half = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
                    val small = Bitmap.createScaledBitmap(half, w, h, true)
                    val t0 = System.nanoTime()
                    val shape = PageDetector.detect(PixelOps.pixelsOf(small), w, h, true)
                    val t1 = System.nanoTime()
                    val name = f.nameWithoutExtension
                    val pages = PageDetector.detectPages(PixelOps.pixelsOf(small), w, h)
                    log += "$name # ${pages.size} 页"
                    if (name.startsWith("4") || pages.size > 1) {
                        val src = PageFlattener.Image(PixelOps.pixelsOf(bmp), bmp.width, bmp.height)
                        pages.forEachIndexed { i, sh ->
                            val o = DocumentEdgeDetector.pickFlattest(src, sh, 1600)
                            File(dir, "${name}_page$i.png").outputStream().use { PixelOps.bitmapOf(o.px, o.w, o.h).compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                    }
                    if (name.startsWith("4")) return@submit
                    if (shape == null) {
                        log += "$name: 没有检测到纸张"
                    } else {
                        val src = PageFlattener.Image(PixelOps.pixelsOf(bmp), bmp.width, bmp.height)
                        fun save(i: PageFlattener.Image, k: String) = File(dir, "${name}_$k.png").outputStream().use {
                            PixelOps.bitmapOf(i.px, i.w, i.h).compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        // old：只按四角做透视（上一版的做法）
                        save(PageFlattener.flatten(src, PageFlattener.Shape(shape.quad), 2800), "old")
                        val t2 = System.nanoTime()
                        val flat = DocumentEdgeDetector.pickFlattest(src, shape, 2800)
                        val text = PageFlattener.straightenText(flat)
                        val t3 = System.nanoTime()
                        val geo = PageFlattener.flatten(src, shape, 2800)
                        save(PageFlattener.straightenText(geo) ?: geo, "geo")
                        val ai = PageFlattener.flattenWithModel(src, shape, 2800, DocumentEdgeDetector.model!!)
                        val aiText = ai?.let { PageFlattener.straightenText(it) ?: it }
                        if (aiText != null) save(aiText, "ai")
                        fun mm(i: PageFlattener.Image?) = i?.let { PageFlattener.roughness(it) }?.let { "%.2f".format(it * 297) }
                        log += "$name ~ 几何${mm(geo)}->${mm(PageFlattener.straightenText(geo) ?: geo)} 模型${mm(ai)}->${mm(aiText)}"
                        File(dir, "$name.quad").writeText(shape.quad.encode())
                        save(text ?: flat, "new")
                        val sides = listOf(shape.top, shape.right, shape.bottom, shape.left)
                            .map { a -> a?.maxByOrNull { v -> abs(v) }?.let { "%.3f".format(it) } }
                        log += "$name: 弯边=$sides 收边=${shape.inset.map { "%.3f".format(it) }} 文字拉直=${text != null} 模型=${!flat.px.contentEquals(geo.px)} 起伏=${PageFlattener.roughness(geo)?.times(297)}->${PageFlattener.roughness(text ?: flat)?.times(297)}mm " +
                            "检测${(t1 - t0) / 1000000}ms 拉平${(t3 - t2) / 1000000}ms ${flat.w}x${flat.h}"
                    }
                } catch (t: Throwable) {
                    log += "${f.name}: $t"
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(5, TimeUnit.MINUTES)
        File(dir, "log.txt").writeText((if (only.isEmpty()) log.sorted() else log).joinToString("\n"))
    }
}
