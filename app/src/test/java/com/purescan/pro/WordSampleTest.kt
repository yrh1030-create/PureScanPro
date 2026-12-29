package com.purescan.pro

import com.purescan.pro.utils.DocxToHtml
import com.purescan.pro.utils.FileImportAndScanSimUtils
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 把一个目录里的 Word / Excel 转成待分页的网页，供电脑浏览器画出来对照：-Dscan.word=目录 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WordSampleTest {
    @Test
    fun convert() {
        val dir = System.getProperty("scan.word")?.let { File(it) }
        assumeTrue(dir != null && dir.isDirectory)
        dir!!.listFiles { f -> f.extension == "docx" || f.extension == "xlsx" }!!.sorted().forEach { f ->
            val out = File(dir, f.nameWithoutExtension).apply { deleteRecursively(); mkdirs() }
            val t0 = System.nanoTime()
            val docs = if (f.extension == "docx") DocxToHtml.convert(f, File(out, "media")) else FileImportAndScanSimUtils.xlsxToHtml(f)
            println("${f.name}: ${docs.size} 节 ${(System.nanoTime() - t0) / 1000000} ms，丢图 ${docs.sumOf { it.lostPictures }}")
            docs.forEachIndexed { i, d ->
                File(out, "s$i.html").writeText(d.html())
                File(out, "s$i.json").writeText(d.args(d.startNo ?: 1, 0))
            }
        }
    }
}
