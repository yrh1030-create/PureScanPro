package com.purescan.pro

import androidx.test.core.app.ApplicationProvider
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.UvDocModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 从照片入库到成品出来要多久：-Dscan.samples=目录 -Dscan.speed=1 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class SpeedTest {
    @Test
    fun timePerPage() = runBlocking<Unit> {
        val dir = System.getProperty("scan.samples")?.let { File(it) }
        assumeTrue(dir != null && System.getProperty("scan.speed") != null)
        nu.pattern.OpenCV.loadLocally()
        DocumentEdgeDetector::class.java.declaredMethods.first { it.name.startsWith("markLoaded") }.invoke(DocumentEdgeDetector)
        DocumentEdgeDetector.model = UvDocModel { File("src/main/assets/uvdoc_grid.onnx").readBytes() }
        val repo = ApplicationProvider.getApplicationContext<android.app.Application>().appContainer.repository
        val doc = repo.createDocument("速度")
        val log = StringBuilder()
        for (n in listOf("10_flat_easy", "21_keyboard", "02_book_stack")) {
            val ms = (0 until 7).map {
                val raw = repo.store.newPageFile("raw").also { File(dir, "$n.jpg").copyTo(it) }
                val t = System.nanoTime()
                val id = repo.addRawPage(doc, raw, null, autoCrop = true, quad = null)
                while (repo.getPages(doc).first { it.id == id }.let { it.isProcessing || it.pendingInit }) delay(5)
                (System.nanoTime() - t) / 1_000_000
            }
            log.append("$n 每页 ${ms}ms 中位 ${ms.drop(2).sorted()[2]}ms\n")
        }
        File(System.getProperty("scan.speed")!!).writeText(log.toString())
    }
}
