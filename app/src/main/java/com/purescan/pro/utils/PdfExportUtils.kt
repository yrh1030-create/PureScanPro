package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** PDF 压缩档位 */
enum class PdfQuality(val label: String, val maxSide: Int, val jpegQuality: Int) {
    HIGH("高清原图", 3000, 92),
    STANDARD("标准清晰（推荐）", 2000, 80),
    COMPACT("极速压缩（适配微信发送）", 1400, 55),
}

enum class PdfPageSize(val label: String) {
    A4("A4 纸张"),
    FIT_IMAGE("跟随图片尺寸"),
}

/** 导出所需的页面信息（与数据层解耦） */
data class PageSource(val imagePath: String, val rotationDegrees: Int)

/**
 * 流式防 OOM 多页 PDF 生成器。
 *
 * 为什么不用 android.graphics.pdf.PdfDocument：它会把位图以无损 Flate 方式写入，
 * 50 页扫描件动辄上百 MB，且无法分档压缩。这里实现了一个极简的 PDF 写出器，
 * 直接把 JPEG 字节作为 /DCTDecode 图像嵌入：每页“读取 -> 旋转缩放 -> 压缩 -> 写盘 -> recycle”，
 * 任意时刻内存中只有一页图像。输出为纯图像型（不可编辑）PDF，正适合“扫描件”报送。
 */
object PdfExportUtils {

    data class Options(
        val quality: PdfQuality = PdfQuality.STANDARD,
        val pageSize: PdfPageSize = PdfPageSize.A4,
        /** 页脚添加 “第 n 页 / 共 N 页” */
        val pageNumbers: Boolean = false,
    )

    suspend fun exportPdf(
        pages: List<PageSource>,
        out: File,
        title: String,
        options: Options,
        onProgress: (Int, Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        out.parentFile?.mkdirs()
        val total = pages.size
        JpegPdfWriter(FileOutputStream(out)).use { writer ->
            pages.forEachIndexed { index, page ->
                ensureActive()
                var bmp = BitmapUtils.decodeSampled(page.imagePath, options.quality.maxSide)
                    ?: Bitmap.createBitmap(1240, 1754, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                bmp = BitmapUtils.rotateAndRecycle(bmp, page.rotationDegrees)
                if (options.pageNumbers) {
                    bmp = stampPageNumber(bmp, index + 1, total)
                }
                val jpeg = ByteArrayOutputStream(512 * 1024)
                bmp.compress(Bitmap.CompressFormat.JPEG, options.quality.jpegQuality, jpeg)
                val iw = bmp.width
                val ih = bmp.height
                bmp.recycle()

                val landscape = iw > ih
                val (pw, ph) = when (options.pageSize) {
                    PdfPageSize.A4 -> if (landscape) 841.89f to 595.28f else 595.28f to 841.89f
                    PdfPageSize.FIT_IMAGE -> {
                        // 以 A4 宽度为基准按图片比例
                        val baseW = if (landscape) 841.89f else 595.28f
                        baseW to baseW * ih / iw
                    }
                }
                val s = min(pw / iw, ph / ih)
                val dw = iw * s
                val dh = ih * s
                writer.addJpegPage(jpeg.toByteArray(), iw, ih, pw, ph, (pw - dw) / 2f, (ph - dh) / 2f, dw, dh)
                onProgress(index + 1, total)
            }
            writer.finish(title)
        }
        out
    }

    private fun stampPageNumber(src: Bitmap, n: Int, total: Int): Bitmap {
        val b = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true).also { src.recycle() }
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(60, 60, 60)
            textSize = max(18f, b.width / 55f)
            textAlign = Paint.Align.CENTER
        }
        c.drawText("第 $n 页 / 共 $total 页", b.width / 2f, b.height - p.textSize * 0.9f, p)
        return b
    }

    // ------------------------------------------------------------------
    // 极简 PDF 1.4 写出器（JPEG 直接嵌入）
    // ------------------------------------------------------------------

    private class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }

    class JpegPdfWriter(output: OutputStream) : AutoCloseable {
        private val os = CountingStream(BufferedOutputStream(output, 256 * 1024))
        private val offsets = HashMap<Int, Long>()
        private val pageObjs = ArrayList<Int>()
        private var nextObj = 3 // 1 = Catalog, 2 = Pages
        private var finished = false

        init {
            writeAscii("%PDF-1.4\n")
            os.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
        }

        private fun writeAscii(s: String) = os.write(s.toByteArray(Charsets.ISO_8859_1))

        private fun beginObj(id: Int) {
            offsets[id] = os.count
            writeAscii("$id 0 obj\n")
        }

        private fun endObj() = writeAscii("endobj\n")

        private fun f(v: Float) = String.format(Locale.US, "%.2f", v)

        fun addJpegPage(jpeg: ByteArray, imgW: Int, imgH: Int, pageW: Float, pageH: Float, x: Float, y: Float, w: Float, h: Float) {
            val imgObj = nextObj++
            val contentObj = nextObj++
            val pageObj = nextObj++

            beginObj(imgObj)
            writeAscii("<< /Type /XObject /Subtype /Image /Width $imgW /Height $imgH /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
            os.write(jpeg)
            writeAscii("\nendstream\n")
            endObj()

            val content = "q\n${f(w)} 0 0 ${f(h)} ${f(x)} ${f(y)} cm\n/Im0 Do\nQ\n".toByteArray(Charsets.ISO_8859_1)
            beginObj(contentObj)
            writeAscii("<< /Length ${content.size} >>\nstream\n")
            os.write(content)
            writeAscii("\nendstream\n")
            endObj()

            beginObj(pageObj)
            writeAscii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${f(pageW)} ${f(pageH)}] /Resources << /XObject << /Im0 $imgObj 0 R >> >> /Contents $contentObj 0 R >>\n")
            endObj()
            pageObjs += pageObj
        }

        /** PDF 字符串用 UTF-16BE 十六进制编码，支持中文标题 */
        private fun pdfText(s: String): String {
            val sb = StringBuilder("<FEFF")
            for (ch in s) sb.append(String.format(Locale.US, "%04X", ch.code))
            sb.append('>')
            return sb.toString()
        }

        fun finish(title: String) {
            if (finished) return
            finished = true
            beginObj(2)
            writeAscii("<< /Type /Pages /Kids [${pageObjs.joinToString(" ") { "$it 0 R" }}] /Count ${pageObjs.size} >>\n")
            endObj()
            beginObj(1)
            writeAscii("<< /Type /Catalog /Pages 2 0 R >>\n")
            endObj()
            val infoObj = nextObj++
            val date = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
            beginObj(infoObj)
            writeAscii("<< /Title ${pdfText(title)} /Producer ${pdfText("全能纯净扫 PureScan Pro")} /CreationDate (D:$date) >>\n")
            endObj()

            val size = nextObj
            val xref = os.count
            writeAscii("xref\n0 $size\n")
            writeAscii("0000000000 65535 f \n")
            for (i in 1 until size) {
                val off = offsets[i] ?: 0L
                writeAscii(String.format(Locale.US, "%010d 00000 n \n", off))
            }
            writeAscii("trailer\n<< /Size $size /Root 1 0 R /Info $infoObj 0 R >>\nstartxref\n$xref\n%%EOF\n")
            os.flush()
        }

        override fun close() {
            os.close()
        }
    }
}
