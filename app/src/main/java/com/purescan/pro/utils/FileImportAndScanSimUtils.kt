package com.purescan.pro.utils

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.Xml
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 外部文件导入与“仿真扫描件”渲染：
 *  - .zip：安全解压（Zip Slip 路径穿越校验 + 压缩炸弹限制 + GBK 文件名兼容），递归展开，自然排序，过滤 __MACOSX 等垃圾；
 *  - .docx：ZipFile + XmlPullParser 解析段落 / 表格 / 内嵌图片 -> A4 排版 HTML；
 *  - .xlsx：解析多 Sheet、共享字符串、合并单元格、边框/加粗/对齐/日期格式 -> HTML 表格；
 *  - HTML -> 离屏 WebView 按 A4 智能分页截取高清 Bitmap；
 *  - .pdf：PdfRenderer 逐页渲染。
 * 仿真扫描滤镜本身在 [ImageFilterUtils.simulateScan]，由页面渲染流水线统一施加。
 */
object FileImportAndScanSimUtils {

    private const val TAG = "FileImport"

    enum class Kind { IMAGE, PDF, DOCX, XLSX, ZIP, UNSUPPORTED }

    data class ImportItem(val file: File, val displayName: String, val kind: Kind)

    data class CollectResult(val items: List<ImportItem>, val skipped: List<String>)

    /** 页边距（CSS px，1 CSS px = 1/96 英寸） */
    data class Margins(val top: Float, val right: Float, val bottom: Float, val left: Float)

    data class HtmlDoc(val html: String, val landscape: Boolean, val margins: Margins)

    /** 导入页面的渲染分辨率：A4 @200dpi */
    const val PAGE_PX_SHORT = 1654
    const val PAGE_PX_LONG = 2339

    private const val MAX_ZIP_TOTAL_BYTES = 1024L * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 3000
    private const val MAX_ZIP_DEPTH = 3
    private const val MAX_HTML_PAGES = 400
    private const val PB_TOKEN = "\u0000PB\u0000"

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")

    // =====================================================================
    // 文件收集 / 类型识别 / ZIP 安全解压
    // =====================================================================

    suspend fun collectItems(context: Context, uris: List<Uri>, workDir: File): CollectResult =
        withContext(Dispatchers.IO) {
            val items = ArrayList<ImportItem>()
            val skipped = ArrayList<String>()
            uris.forEachIndexed { idx, uri ->
                val name = BitmapUtils.displayName(context, uri) ?: "file_$idx"
                val dest = File(workDir, "in_${idx}_" + BitmapUtils.sanitizeFileName(name, "file"))
                try {
                    BitmapUtils.copyUriToFile(context, uri, dest)
                    expand(dest, name, workDir, 0, items, skipped)
                } catch (e: Exception) {
                    Log.w(TAG, "读取失败 $name", e)
                    skipped += "$name（${e.message ?: "读取失败"}）"
                }
            }
            CollectResult(items, skipped)
        }

    private fun expand(file: File, name: String, workDir: File, depth: Int, out: MutableList<ImportItem>, skipped: MutableList<String>) {
        when (val kind = detectKind(file, name)) {
            Kind.ZIP -> {
                if (depth >= MAX_ZIP_DEPTH) {
                    skipped += "$name（压缩包嵌套过深）"
                    return
                }
                val dir = File(workDir, "zip_${UUID.randomUUID()}")
                val files = safeUnzip(file, dir, skipped)
                for ((rel, f) in files) expand(f, rel.substringAfterLast('/'), workDir, depth + 1, out, skipped)
            }
            Kind.UNSUPPORTED -> skipped += "$name（不支持的格式，旧版 .doc/.xls 请先另存为 .docx/.xlsx）"
            else -> out += ImportItem(file, name, kind)
        }
    }

    fun detectKind(file: File, name: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        when (ext) {
            in IMAGE_EXT -> return Kind.IMAGE
            "pdf" -> return Kind.PDF
            "docx" -> return Kind.DOCX
            "xlsx" -> return Kind.XLSX
            "zip" -> return zipKind(file)
            "doc", "xls", "ppt", "pptx", "rar", "7z", "wps", "et", "txt" -> return Kind.UNSUPPORTED
        }
        val head = ByteArray(8)
        val n = try { FileInputStream(file).use { it.read(head) } } catch (e: Exception) { -1 }
        if (n >= 4) {
            if (head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
                head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()
            ) return Kind.PDF
            if (head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) {
                return zipKind(file)
            }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return if (o.outWidth > 0) Kind.IMAGE else Kind.UNSUPPORTED
    }

    private fun zipKind(file: File): Kind = try {
        ZipFile(file).use { z ->
            when {
                z.getEntry("word/document.xml") != null -> Kind.DOCX
                z.getEntry("xl/workbook.xml") != null -> Kind.XLSX
                else -> Kind.ZIP
            }
        }
    } catch (e: Exception) {
        Kind.ZIP
    }

    private fun isJunk(path: String): Boolean {
        val segs = path.split('/')
        if (segs.any { it.startsWith("__MACOSX") || (it.startsWith(".") && it.isNotEmpty()) }) return true
        val last = segs.lastOrNull()?.lowercase(Locale.ROOT) ?: return true
        return last == "thumbs.db" || last == "desktop.ini" || last.startsWith("~$")
    }

    /**
     * 安全解压：
     *  - Zip Slip：校验每个条目解压后的规范路径必须位于目标目录内，否则拒绝该条目；
     *  - 压缩炸弹：限制总解压大小与条目数；
     *  - 文件名编码：先按 UTF-8，失败自动按 GBK（Windows 中文压缩包）重试。
     * 返回（相对路径, 文件）列表，已按自然顺序排序（1.jpg, 2.jpg, 10.jpg）。
     */
    fun safeUnzip(zip: File, destDir: File, skipped: MutableList<String>): List<Pair<String, File>> {
        val charsets = listOf(Charsets.UTF_8, Charset.forName("GBK"))
        var lastError: Exception? = null
        for (cs in charsets) {
            try {
                destDir.deleteRecursively()
                return unzipWith(zip, destDir, cs, skipped)
            } catch (e: IllegalArgumentException) {
                lastError = e // 文件名编码不匹配，换编码重试
            }
        }
        throw IOException("压缩包文件名编码无法识别", lastError)
    }

    private fun unzipWith(zip: File, destDir: File, cs: Charset, skipped: MutableList<String>): List<Pair<String, File>> {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath + File.separator
        val result = ArrayList<Pair<String, File>>()
        var total = 0L
        var count = 0
        val buf = ByteArray(64 * 1024)
        ZipInputStream(BufferedInputStream(FileInputStream(zip)), cs).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val name = e.name.replace('\\', '/')
                if (!e.isDirectory && !isJunk(name)) {
                    val target = File(destDir, name)
                    val canon = target.canonicalPath
                    if (!canon.startsWith(canonicalDest)) {
                        // Zip Slip 路径穿越攻击：拒绝写出
                        Log.w(TAG, "拒绝非法路径条目：$name")
                        skipped += "$name（非法路径，已拦截）"
                    } else {
                        if (++count > MAX_ZIP_ENTRIES) throw IOException("压缩包文件数量过多（>$MAX_ZIP_ENTRIES）")
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                total += n
                                if (total > MAX_ZIP_TOTAL_BYTES) throw IOException("压缩包解压后体积过大（>1GB）")
                                fos.write(buf, 0, n)
                            }
                        }
                        result += name to target
                    }
                }
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        return result.sortedWith { a, b -> naturalCompare(a.first, b.first) }
    }

    /** 自然排序：数字段按数值比较 */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca in '0'..'9' && cb in '0'..'9') {
                val si = i
                while (i < a.length && a[i] in '0'..'9') i++
                val sj = j
                while (j < b.length && b[j] in '0'..'9') j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    // =====================================================================
    // PDF -> 页面图像
    // =====================================================================

    suspend fun renderPdf(file: File, onPage: suspend (Bitmap, Int, Int) -> Unit): Int = withContext(Dispatchers.IO) {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(pfd)
        } catch (e: SecurityException) {
            pfd.close()
            throw IOException("PDF 已加密，无法导入")
        }
        try {
            val n = renderer.pageCount
            for (i in 0 until n) {
                val page = renderer.openPage(i)
                val scale = 200f / 72f
                var w = page.width * scale
                var h = page.height * scale
                val s = min(1f, PAGE_PX_LONG.toFloat() / max(w, h))
                w *= s
                h *= s
                val bmp = Bitmap.createBitmap(max(1, w.roundToInt()), max(1, h.roundToInt()), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                onPage(bmp, i, n)
            }
            n
        } finally {
            renderer.close()
            pfd.close()
        }
    }

    // =====================================================================
    // 通用 XML 辅助
    // =====================================================================

    private fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

    private fun newParser(): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
    }

    private fun skipSubtree(p: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun readRels(zip: ZipFile, path: String): Map<String, String> {
        val map = HashMap<String, String>()
        val e = zip.getEntry(path) ?: return map
        zip.getInputStream(e).use { ins ->
            val p = newParser()
            p.setInput(ins, "UTF-8")
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "Relationship" && p.attr("TargetMode") != "External") {
                    val id = p.attr("Id")
                    val t = p.attr("Target")
                    if (id != null && t != null) map[id] = t
                }
                ev = p.next()
            }
        }
        return map
    }

    private fun resolvePath(base: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val stack = ArrayList<String>()
        for (p in "$base/$target".split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                else -> stack += p
            }
        }
        return stack.joinToString("/")
    }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '&' -> sb.append("&amp;")
                '"' -> sb.append("&quot;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun wrapHtml(body: String, css: String) =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>$css</style></head><body>$body</body></html>"

    // =====================================================================
    // DOCX -> HTML
    // =====================================================================

    private const val DOCX_CSS = """
        html,body{margin:0;padding:0;background:#fff;}
        body{font-family:"Times New Roman","SimSun","Songti SC","Noto Serif CJK SC",serif;font-size:10.5pt;line-height:1.5;color:#000;}
        p,h1,h2,h3,h4,h5,h6{margin:0 0 3pt 0;white-space:pre-wrap;word-wrap:break-word;min-height:1.2em;}
        h1{font-size:18pt;} h2{font-size:15pt;} h3{font-size:13pt;} h4,h5,h6{font-size:11pt;}
        table{border-collapse:collapse;width:100%;max-width:100%;margin:3pt 0;}
        td{border:1px solid #000;padding:2pt 4pt;vertical-align:top;word-break:break-all;}
        table.nb td{border:none;}
        td p{margin:0;}
        img{max-width:100%;height:auto;}
        .pb{height:0;margin:0;padding:0;}
    """

    private class Para {
        val sb = StringBuilder()
        var align: String? = null
        var style: String? = null
        var list = false
        var breakBefore = false
        var indent = 0f
        var firstLine = 0f
        var firstLineEm = 0f
    }

    private class Run {
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var sizePt = 0f
        var color: String? = null
        var vert: String? = null

        fun css(): String {
            val s = StringBuilder()
            if (bold) s.append("font-weight:bold;")
            if (italic) s.append("font-style:italic;")
            if (underline || strike) {
                s.append("text-decoration:")
                if (underline) s.append("underline ")
                if (strike) s.append("line-through")
                s.append(";")
            }
            if (sizePt > 0f) s.append("font-size:${sizePt}pt;")
            color?.let { s.append("color:#$it;") }
            return s.toString()
        }
    }

    private class Cell {
        var opened = false
        var span = 1
        var vmerge: String? = null
        var shade: String? = null
    }

    private class Table {
        var opened = false
        var noneBorders = 0
    }

    private fun isOn(p: XmlPullParser): Boolean {
        val v = p.attr("w:val") ?: return true
        return v != "0" && v != "false" && v != "off" && v != "none"
    }

    private fun headingLevel(style: String?): Int {
        val s = style?.lowercase(Locale.ROOT) ?: return 0
        if (s == "title") return 1
        Regex("heading\\s*(\\d)").find(s)?.let { return it.groupValues[1].toInt() }
        if (s.matches(Regex("[1-6]"))) return s.toInt()
        return 0
    }

    private fun renderPara(p: Para): String {
        val level = headingLevel(p.style)
        val tag = if (level in 1..6) "h$level" else "p"
        val st = StringBuilder()
        when (p.align) {
            "center" -> st.append("text-align:center;")
            "right", "end" -> st.append("text-align:right;")
            "both", "distribute" -> st.append("text-align:justify;")
        }
        if (p.indent > 0f) st.append("margin-left:${p.indent.roundToInt()}px;")
        if (p.firstLineEm > 0f) st.append("text-indent:${p.firstLineEm}em;")
        else if (p.firstLine > 0f) st.append("text-indent:${p.firstLine.roundToInt()}px;")
        val open = "<$tag" + (if (st.isNotEmpty()) " style=\"$st\"" else "") + ">"
        val close = "</$tag>"
        var content = p.sb.toString()
        if (p.list) content = "• $content"
        content = content.replace(PB_TOKEN, "$close<div class=\"pb\"></div>$open")
        val pre = if (p.breakBefore) "<div class=\"pb\"></div>" else ""
        return pre + open + content + close
    }

    fun docxToHtml(docx: File, mediaDir: File): HtmlDoc {
        mediaDir.mkdirs()
        ZipFile(docx).use { zip ->
            val rels = readRels(zip, "word/_rels/document.xml.rels")
            val entry = zip.getEntry("word/document.xml") ?: throw IOException("不是有效的 Word(.docx) 文档")
            val body = StringBuilder()
            var landscape = false
            var margins = Margins(96f, 120f, 96f, 120f)
            val paras = ArrayList<Para>()
            val runs = ArrayList<Run>()
            val cells = ArrayList<Cell>()
            val tables = ArrayList<Table>()
            var inPPr = 0
            var inRPr = 0
            var inTcPr = 0
            var inTblBorders = false
            var extW = 0f
            val extracted = HashMap<String, String>()

            fun ensureCell() {
                val c = cells.lastOrNull() ?: return
                if (c.opened) return
                c.opened = true
                body.append("<td")
                if (c.span > 1) body.append(" colspan=\"").append(c.span).append('"')
                val st = StringBuilder()
                when (c.vmerge) {
                    "restart" -> st.append("border-bottom:none;")
                    "continue" -> st.append("border-top:none;border-bottom:none;")
                }
                c.shade?.let { st.append("background:#").append(it).append(';') }
                if (st.isNotEmpty()) body.append(" style=\"").append(st).append('"')
                body.append('>')
            }

            fun openTable() {
                val t = tables.lastOrNull() ?: return
                if (!t.opened) {
                    t.opened = true
                    body.append(if (t.noneBorders >= 4) "<table class=\"nb\">" else "<table>")
                }
            }

            fun sink(): StringBuilder = paras.lastOrNull()?.sb ?: body

            fun imgTag(rid: String?, widthPx: Float): String {
                val t = rid?.let { rels[it] } ?: return ""
                val path = resolvePath("word", t)
                val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext !in setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")) return ""
                val local = extracted[path] ?: run {
                    val e = zip.getEntry(path) ?: return ""
                    val f = File(mediaDir, "img_${extracted.size}.$ext")
                    zip.getInputStream(e).use { i -> FileOutputStream(f).use { i.copyTo(it) } }
                    extracted[path] = f.absolutePath
                    f.absolutePath
                }
                val ws = if (widthPx > 1f) "width:${widthPx.roundToInt()}px;" else ""
                return "<img src=\"file://$local\" style=\"$ws\"/>"
            }

            fun appendText(txt: String) {
                val r = runs.lastOrNull()
                var s = esc(txt)
                val css = r?.css().orEmpty()
                if (css.isNotEmpty()) s = "<span style=\"$css\">$s</span>"
                when (r?.vert) {
                    "superscript" -> s = "<sup>$s</sup>"
                    "subscript" -> s = "<sub>$s</sub>"
                }
                sink().append(s)
            }

            val p = newParser()
            zip.getInputStream(entry).use { ins ->
                p.setInput(ins, "UTF-8")
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        val runProp = inRPr > 0 && inPPr == 0
                        when (p.name) {
                            "mc:Fallback" -> skipSubtree(p) // 避免文本框 / 图片重复渲染
                            "w:p" -> {
                                ensureCell()
                                paras += Para()
                            }
                            "w:pPr" -> inPPr++
                            "w:rPr" -> inRPr++
                            "w:tcPr" -> inTcPr++
                            "w:jc" -> if (inPPr > 0) paras.lastOrNull()?.align = p.attr("w:val")
                            "w:pStyle" -> if (inPPr > 0) paras.lastOrNull()?.style = p.attr("w:val")
                            "w:numPr" -> if (inPPr > 0) paras.lastOrNull()?.list = true
                            "w:pageBreakBefore" -> if (inPPr > 0 && isOn(p)) paras.lastOrNull()?.breakBefore = true
                            "w:ind" -> if (inPPr > 0) paras.lastOrNull()?.let { para ->
                                (p.attr("w:left") ?: p.attr("w:start"))?.toFloatOrNull()?.let { para.indent = it / 15f }
                                p.attr("w:firstLine")?.toFloatOrNull()?.let { para.firstLine = it / 15f }
                                p.attr("w:firstLineChars")?.toFloatOrNull()?.let { para.firstLineEm = it / 100f }
                            }
                            "w:r" -> runs += Run()
                            "w:b" -> if (runProp) runs.lastOrNull()?.bold = isOn(p)
                            "w:i" -> if (runProp) runs.lastOrNull()?.italic = isOn(p)
                            "w:u" -> if (runProp) runs.lastOrNull()?.underline = p.attr("w:val") != "none"
                            "w:strike", "w:dstrike" -> if (runProp) runs.lastOrNull()?.strike = isOn(p)
                            "w:sz" -> if (runProp) p.attr("w:val")?.toFloatOrNull()?.let { runs.lastOrNull()?.sizePt = it / 2f }
                            "w:color" -> if (runProp) {
                                val c = p.attr("w:val")
                                if (c != null && c != "auto" && c.matches(Regex("[0-9A-Fa-f]{6}"))) runs.lastOrNull()?.color = c
                            }
                            "w:vertAlign" -> if (runProp) runs.lastOrNull()?.vert = p.attr("w:val")
                            "w:t" -> if (inPPr == 0) appendText(p.nextText() ?: "")
                            "w:tab" -> if (inPPr == 0 && runs.isNotEmpty()) sink().append("　　")
                            "w:br" -> if (runs.isNotEmpty()) {
                                if (p.attr("w:type") == "page") sink().append(PB_TOKEN) else sink().append("<br/>")
                            }
                            "w:cr" -> if (runs.isNotEmpty()) sink().append("<br/>")
                            "wp:extent" -> extW = (p.attr("cx")?.toFloatOrNull() ?: 0f) / 9525f
                            "a:blip" -> sink().append(imgTag(p.attr("r:embed"), extW))
                            "v:imagedata" -> sink().append(imgTag(p.attr("r:id"), 0f))
                            "w:tbl" -> {
                                ensureCell()
                                tables += Table()
                            }
                            "w:tblBorders" -> inTblBorders = true
                            "w:top", "w:left", "w:bottom", "w:right", "w:start", "w:end", "w:insideH", "w:insideV" ->
                                if (inTblBorders) {
                                    val v = p.attr("w:val")
                                    if (v == "none" || v == "nil") tables.lastOrNull()?.let { it.noneBorders++ }
                                }
                            "w:tr" -> {
                                openTable()
                                body.append("<tr>")
                            }
                            "w:tc" -> cells += Cell()
                            "w:gridSpan" -> if (inTcPr > 0) cells.lastOrNull()?.span = p.attr("w:val")?.toIntOrNull() ?: 1
                            "w:vMerge" -> if (inTcPr > 0) cells.lastOrNull()?.vmerge = p.attr("w:val") ?: "continue"
                            "w:shd" -> if (inTcPr > 0) {
                                val f = p.attr("w:fill")
                                if (f != null && f.matches(Regex("[0-9A-Fa-f]{6}")) && !f.equals("FFFFFF", true)) cells.lastOrNull()?.shade = f
                            }
                            "w:pgSz" -> {
                                val pw = p.attr("w:w")?.toFloatOrNull()
                                val ph = p.attr("w:h")?.toFloatOrNull()
                                landscape = p.attr("w:orient") == "landscape" || (pw != null && ph != null && pw > ph)
                            }
                            "w:pgMar" -> {
                                fun tw(n: String, def: Float) = ((p.attr(n)?.toFloatOrNull() ?: (def * 15f)) / 15f).coerceIn(20f, 200f)
                                margins = Margins(tw("w:top", 96f), tw("w:right", 120f), tw("w:bottom", 96f), tw("w:left", 120f))
                            }
                        }
                    } else if (ev == XmlPullParser.END_TAG) {
                        when (p.name) {
                            "w:p" -> if (paras.isNotEmpty()) {
                                val para = paras.removeAt(paras.size - 1)
                                val html = renderPara(para)
                                val parent = paras.lastOrNull()
                                if (parent != null) parent.sb.append("<span style=\"display:block\">").append(html).append("</span>")
                                else {
                                    ensureCell()
                                    body.append(html)
                                }
                            }
                            "w:pPr" -> inPPr--
                            "w:rPr" -> inRPr--
                            "w:tcPr" -> {
                                inTcPr--
                                ensureCell()
                            }
                            "w:r" -> if (runs.isNotEmpty()) runs.removeAt(runs.size - 1)
                            "w:tc" -> {
                                ensureCell()
                                body.append("</td>")
                                if (cells.isNotEmpty()) cells.removeAt(cells.size - 1)
                            }
                            "w:tr" -> body.append("</tr>")
                            "w:tbl" -> {
                                openTable()
                                body.append("</table>")
                                if (tables.isNotEmpty()) tables.removeAt(tables.size - 1)
                            }
                            "w:tblBorders" -> inTblBorders = false
                        }
                    }
                    ev = p.next()
                }
            }
            return HtmlDoc(wrapHtml(body.toString(), DOCX_CSS), landscape, margins)
        }
    }

    // =====================================================================
    // XLSX -> HTML（每个 Sheet 一个 HtmlDoc）
    // =====================================================================

    private const val XLSX_CSS = """
        html,body{margin:0;padding:0;background:#fff;}
        body{font-family:"SimSun","Songti SC","Noto Sans CJK SC",sans-serif;font-size:10pt;color:#000;}
        table{border-collapse:collapse;table-layout:fixed;}
        td{padding:1px 3px;vertical-align:middle;overflow:hidden;word-break:break-all;white-space:pre-wrap;line-height:1.3;}
        table.grid td{border:1px solid #888;}
    """

    private class Xf(val numFmtId: Int, val fontId: Int, val fillId: Int, val borderId: Int, val hAlign: String?)

    private class XStyles(
        val xfs: List<Xf>,
        val bold: List<Boolean>,
        val fills: List<String?>,
        val borders: List<BooleanArray>,
        val numFmts: Map<Int, String>,
    ) {
        fun xf(i: Int) = xfs.getOrNull(i)
        fun hasBorder(i: Int): Boolean = xf(i)?.let { x -> borders.getOrNull(x.borderId)?.any { it } } ?: false
    }

    private class XCell(val text: String, val style: Int, val numeric: Boolean)

    private class XSheet(
        val cells: HashMap<Long, XCell>,
        val maxRow: Int,
        val maxCol: Int,
        val merges: List<IntArray>,
        val colWidths: Map<Int, Float>,
        val rowHeights: Map<Int, Float>,
    )

    private fun key(r: Int, c: Int) = (r.toLong() shl 20) or c.toLong()

    /** "AB12" -> (row=11, col=27)，0 起始 */
    private fun parseRef(ref: String): IntArray? {
        var col = 0
        var i = 0
        while (i < ref.length && ref[i].isLetter()) {
            col = col * 26 + (ref[i].uppercaseChar() - 'A' + 1)
            i++
        }
        val row = ref.substring(i).toIntOrNull() ?: return null
        if (col == 0) return null
        return intArrayOf(row - 1, col - 1)
    }

    private fun readSharedStrings(zip: ZipFile): List<String> {
        val list = ArrayList<String>()
        val e = zip.getEntry("xl/sharedStrings.xml") ?: return list
        zip.getInputStream(e).use { ins ->
            val p = newParser()
            p.setInput(ins, "UTF-8")
            var cur: StringBuilder? = null
            var inRph = 0
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "si" -> cur = StringBuilder()
                        "rPh" -> inRph++
                        "t" -> {
                            val t = p.nextText() ?: ""
                            if (inRph == 0) cur?.append(t)
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "si" -> {
                            list += cur?.toString().orEmpty()
                            cur = null
                        }
                        "rPh" -> inRph--
                    }
                }
                ev = p.next()
            }
        }
        return list
    }

    private fun readStyles(zip: ZipFile): XStyles {
        val xfs = ArrayList<Xf>()
        val bold = ArrayList<Boolean>()
        val fills = ArrayList<String?>()
        val borders = ArrayList<BooleanArray>()
        val numFmts = HashMap<Int, String>()
        val e = zip.getEntry("xl/styles.xml") ?: return XStyles(xfs, bold, fills, borders, numFmts)
        zip.getInputStream(e).use { ins ->
            val p = newParser()
            p.setInput(ins, "UTF-8")
            var section = ""
            var fontBold = false
            var fillColor: String? = null
            var solid = false
            var sides = BooleanArray(4)
            var curXf: IntArray? = null
            var curAlign: String? = null
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (val n = p.name) {
                        "numFmts", "fonts", "fills", "borders", "cellXfs", "cellStyleXfs", "dxfs" -> section = n
                        "numFmt" -> if (section == "numFmts") {
                            val id = p.attr("numFmtId")?.toIntOrNull()
                            val code = p.attr("formatCode")
                            if (id != null && code != null) numFmts[id] = code
                        }
                        "font" -> if (section == "fonts") fontBold = false
                        "b" -> if (section == "fonts") fontBold = isOnPlain(p)
                        "fill" -> if (section == "fills") { fillColor = null; solid = false }
                        "patternFill" -> if (section == "fills") solid = p.attr("patternType") == "solid"
                        "fgColor" -> if (section == "fills") {
                            val rgb = p.attr("rgb")
                            if (rgb != null && rgb.length >= 6) fillColor = rgb.takeLast(6)
                        }
                        "border" -> if (section == "borders") sides = BooleanArray(4)
                        "left", "start" -> if (section == "borders") sides[0] = hasStyle(p)
                        "right", "end" -> if (section == "borders") sides[1] = hasStyle(p)
                        "top" -> if (section == "borders") sides[2] = hasStyle(p)
                        "bottom" -> if (section == "borders") sides[3] = hasStyle(p)
                        "xf" -> if (section == "cellXfs") {
                            curXf = intArrayOf(
                                p.attr("numFmtId")?.toIntOrNull() ?: 0,
                                p.attr("fontId")?.toIntOrNull() ?: 0,
                                p.attr("fillId")?.toIntOrNull() ?: 0,
                                p.attr("borderId")?.toIntOrNull() ?: 0,
                            )
                            curAlign = null
                        }
                        "alignment" -> if (section == "cellXfs") curAlign = p.attr("horizontal")
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (val n = p.name) {
                        "font" -> if (section == "fonts") bold += fontBold
                        "fill" -> if (section == "fills") fills += if (solid) fillColor else null
                        "border" -> if (section == "borders") borders += sides
                        "xf" -> if (section == "cellXfs") {
                            curXf?.let { xfs += Xf(it[0], it[1], it[2], it[3], curAlign) }
                            curXf = null
                        }
                        "numFmts", "fonts", "fills", "borders", "cellXfs", "cellStyleXfs", "dxfs" -> if (section == n) section = ""
                    }
                }
                ev = p.next()
            }
        }
        return XStyles(xfs, bold, fills, borders, numFmts)
    }

    private fun isOnPlain(p: XmlPullParser): Boolean {
        val v = p.attr("val") ?: return true
        return v != "0" && v != "false"
    }

    private fun hasStyle(p: XmlPullParser): Boolean {
        val s = p.attr("style")
        return s != null && s != "none"
    }

    private fun builtinFormat(id: Int): String = when (id) {
        1 -> "0"
        2 -> "0.00"
        3 -> "#,##0"
        4 -> "#,##0.00"
        9 -> "0%"
        10 -> "0.00%"
        11 -> "0.00E+00"
        37, 38 -> "#,##0"
        39, 40 -> "#,##0.00"
        else -> "General"
    }

    private fun isDateFormat(id: Int, code: String): Boolean {
        if (id in 14..22 || id in 27..36 || id in 45..47 || id in 50..58) return true
        val stripped = code.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\[[^]]*]"), "")
        return stripped.contains(Regex("[yYdDhH]")) || (stripped.contains('m') && stripped.contains('s'))
    }

    private fun formatNumber(d: Double, xf: Xf?, styles: XStyles): String {
        val id = xf?.numFmtId ?: 0
        val code = styles.numFmts[id] ?: builtinFormat(id)
        if (isDateFormat(id, code)) {
            val stripped = code.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\[[^]]*]"), "").lowercase(Locale.ROOT)
            val hasDate = stripped.contains('y') || stripped.contains('d') || id in 14..17 || id == 22 || id in 27..36 || id in 50..58
            val hasTime = stripped.contains('h') || id in 18..22 || id in 45..47
            val pattern = when {
                hasDate && hasTime -> "yyyy-MM-dd HH:mm"
                hasTime -> "HH:mm"
                else -> "yyyy-MM-dd"
            }
            val ms = ((d - 25569.0) * 86400000.0).roundToLong()
            return SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(ms)
        }
        val section = code.substringBefore(';')
        if (section.equals("General", true) || section.isBlank() || section == "@") {
            if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
            return BigDecimal(d).round(MathContext(12)).stripTrailingZeros().toPlainString()
        }
        val percent = section.contains('%')
        val v = if (percent) d * 100 else d
        val decimals = if (section.contains('.')) {
            section.substringAfter('.').takeWhile { it == '0' || it == '#' }.length
        } else 0
        val grouping = section.contains(',')
        val s = String.format(Locale.US, if (grouping) "%,.${decimals}f" else "%.${decimals}f", v)
        return if (percent) "$s%" else s
    }

    private fun parseSheet(zip: ZipFile, entry: java.util.zip.ZipEntry, shared: List<String>, styles: XStyles): XSheet? {
        val cells = HashMap<Long, XCell>()
        val merges = ArrayList<IntArray>()
        val colWidths = HashMap<Int, Float>()
        val rowHeights = HashMap<Int, Float>()
        var maxRow = -1
        var maxCol = -1
        val rowLimit = 3000
        val colLimit = 60
        zip.getInputStream(entry).use { ins ->
            val p = newParser()
            p.setInput(ins, "UTF-8")
            var curRow = -1
            var nextCol = 0
            var cRef: IntArray? = null
            var cType: String? = null
            var cStyle = 0
            var cValue: String? = null
            var inlineText: StringBuilder? = null
            var inIs = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "col" -> {
                            val mn = p.attr("min")?.toIntOrNull() ?: 0
                            val mx = p.attr("max")?.toIntOrNull() ?: mn
                            val wd = p.attr("width")?.toFloatOrNull()
                            val hidden = p.attr("hidden") == "1"
                            if (mn > 0 && wd != null) {
                                for (c in mn..min(mx, colLimit)) colWidths[c - 1] = if (hidden) 0f else wd
                            }
                        }
                        "row" -> {
                            curRow = (p.attr("r")?.toIntOrNull() ?: (curRow + 2)) - 1
                            nextCol = 0
                            p.attr("ht")?.toFloatOrNull()?.let { rowHeights[curRow] = it }
                        }
                        "c" -> {
                            cRef = p.attr("r")?.let { parseRef(it) } ?: intArrayOf(curRow, nextCol)
                            cType = p.attr("t")
                            cStyle = p.attr("s")?.toIntOrNull() ?: 0
                            cValue = null
                            inlineText = null
                        }
                        "v" -> cValue = p.nextText()
                        "f" -> p.nextText() // 公式本身忽略，取缓存值 v
                        "is" -> {
                            inIs = true
                            inlineText = StringBuilder()
                        }
                        "t" -> if (inIs) inlineText?.append(p.nextText() ?: "")
                        "mergeCell" -> p.attr("ref")?.let { ref ->
                            val parts = ref.split(':')
                            if (parts.size == 2) {
                                val a = parseRef(parts[0])
                                val b = parseRef(parts[1])
                                if (a != null && b != null) merges += intArrayOf(a[0], a[1], b[0], b[1])
                            }
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "is" -> inIs = false
                        "c" -> {
                            val ref = cRef
                            if (ref != null && ref[0] in 0 until rowLimit && ref[1] in 0 until colLimit) {
                                val xf = styles.xf(cStyle)
                                val (text, numeric) = when (cType) {
                                    "s" -> (shared.getOrNull(cValue?.trim()?.toIntOrNull() ?: -1) ?: "") to false
                                    "inlineStr" -> inlineText?.toString().orEmpty() to false
                                    "str", "e" -> (cValue ?: "") to false
                                    "b" -> (if (cValue == "1") "TRUE" else "FALSE") to false
                                    else -> {
                                        val d = cValue?.toDoubleOrNull()
                                        if (d == null) (cValue ?: "") to false else formatNumber(d, xf, styles) to true
                                    }
                                }
                                val styled = styles.hasBorder(cStyle) || (xf != null && styles.fills.getOrNull(xf.fillId) != null)
                                if (text.isNotEmpty() || styled) {
                                    cells[key(ref[0], ref[1])] = XCell(text, cStyle, numeric)
                                    if (ref[0] > maxRow) maxRow = ref[0]
                                    if (ref[1] > maxCol) maxCol = ref[1]
                                }
                                nextCol = ref[1] + 1
                            }
                            cRef = null
                        }
                    }
                }
                ev = p.next()
            }
        }
        if (maxRow < 0 || maxCol < 0) return null
        return XSheet(cells, maxRow, maxCol, merges, colWidths, rowHeights)
    }

    fun xlsxToHtml(file: File): List<HtmlDoc> {
        ZipFile(file).use { zip ->
            val sheets = ArrayList<Triple<String, String, Boolean>>()
            zip.getEntry("xl/workbook.xml")?.let { e ->
                zip.getInputStream(e).use { ins ->
                    val p = newParser()
                    p.setInput(ins, "UTF-8")
                    var ev = p.eventType
                    while (ev != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG && p.name == "sheet") {
                            val rid = p.attr("r:id")
                            if (rid != null) sheets += Triple(p.attr("name") ?: "Sheet", rid, p.attr("state") != null && p.attr("state") != "visible")
                        }
                        ev = p.next()
                    }
                }
            } ?: throw IOException("不是有效的 Excel(.xlsx) 文件")
            val rels = readRels(zip, "xl/_rels/workbook.xml.rels")
            val shared = readSharedStrings(zip)
            val styles = readStyles(zip)
            val out = ArrayList<HtmlDoc>()
            for ((_, rid, hidden) in sheets) {
                if (hidden) continue
                val target = rels[rid] ?: continue
                val path = resolvePath("xl", target)
                val e = zip.getEntry(path) ?: continue
                val sheet = parseSheet(zip, e, shared, styles) ?: continue
                out += sheetToHtml(sheet, styles)
            }
            return out
        }
    }

    private fun sheetToHtml(sheet: XSheet, styles: XStyles): HtmlDoc {
        val cols = sheet.maxCol + 1
        val widthsPx = FloatArray(cols) { c -> ((sheet.colWidths[c] ?: 8.43f) * 7f + 5f).coerceAtLeast(0f) }
        val total = widthsPx.sum().coerceAtLeast(1f)
        val margin = 48f
        val portraitContent = 794f - margin * 2
        val landscape = total > portraitContent * 1.05f
        val contentW = (if (landscape) 1123f else 794f) - margin * 2

        val spans = HashMap<Long, IntArray>()
        val covered = HashSet<Long>()
        for (m in sheet.merges) {
            val r1 = m[0]; val c1 = m[1]; val r2 = min(m[2], sheet.maxRow); val c2 = min(m[3], sheet.maxCol)
            if (r1 > sheet.maxRow || c1 > sheet.maxCol) continue
            spans[key(r1, c1)] = intArrayOf(r2 - r1 + 1, c2 - c1 + 1)
            for (r in r1..r2) for (c in c1..c2) if (r != r1 || c != c1) covered += key(r, c)
        }
        val anyBorder = sheet.cells.values.any { styles.hasBorder(it.style) }
        val sb = StringBuilder()
        val tableW = if (total > contentW) "100%" else "${total.roundToInt()}px"
        sb.append("<table class=\"").append(if (anyBorder) "" else "grid").append("\" style=\"width:").append(tableW).append("\">")
        sb.append("<colgroup>")
        for (c in 0 until cols) {
            sb.append("<col style=\"width:").append(String.format(Locale.US, "%.3f", widthsPx[c] / total * 100)).append("%\">")
        }
        sb.append("</colgroup>")
        for (r in 0..sheet.maxRow) {
            val ht = sheet.rowHeights[r]
            sb.append("<tr")
            if (ht != null) sb.append(" style=\"height:").append((ht * 4f / 3f).roundToInt()).append("px\"")
            sb.append('>')
            for (c in 0 until cols) {
                val k = key(r, c)
                if (k in covered) continue
                val cell = sheet.cells[k]
                sb.append("<td")
                spans[k]?.let { s ->
                    if (s[0] > 1) sb.append(" rowspan=\"").append(s[0]).append('"')
                    if (s[1] > 1) sb.append(" colspan=\"").append(s[1]).append('"')
                }
                if (cell != null) {
                    val st = StringBuilder()
                    val xf = styles.xf(cell.style)
                    if (xf != null) {
                        if (styles.bold.getOrNull(xf.fontId) == true) st.append("font-weight:bold;")
                        styles.fills.getOrNull(xf.fillId)?.let { st.append("background:#").append(it).append(';') }
                        styles.borders.getOrNull(xf.borderId)?.let { b ->
                            if (b[0]) st.append("border-left:1px solid #000;")
                            if (b[1]) st.append("border-right:1px solid #000;")
                            if (b[2]) st.append("border-top:1px solid #000;")
                            if (b[3]) st.append("border-bottom:1px solid #000;")
                        }
                    }
                    val align = when (xf?.hAlign) {
                        "center", "centerContinuous" -> "center"
                        "right" -> "right"
                        "left" -> "left"
                        else -> if (cell.numeric) "right" else null
                    }
                    if (align != null) st.append("text-align:").append(align).append(';')
                    if (st.isNotEmpty()) sb.append(" style=\"").append(st).append('"')
                    sb.append('>').append(esc(cell.text))
                } else {
                    sb.append('>')
                }
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        return HtmlDoc(wrapHtml(sb.toString(), XLSX_CSS), landscape, Margins(margin, margin, margin, margin))
    }

    // =====================================================================
    // HTML -> 离屏 WebView -> A4 分页高清 Bitmap
    // =====================================================================

    @Volatile
    private var slowDrawEnabled = false

    private const val METRICS_JS = """
        (function(){
          var de=document.documentElement,b=document.body;
          var h=Math.max(de.scrollHeight,b.scrollHeight,b.offsetHeight);
          var br=[];document.querySelectorAll('.pb').forEach(function(e){br.push(e.getBoundingClientRect().top+window.scrollY);});
          var cs=[];document.querySelectorAll('p,tr,h1,h2,h3,h4,h5,h6,img,li').forEach(function(e){cs.push(e.getBoundingClientRect().bottom+window.scrollY);});
          return JSON.stringify({h:h,b:br,c:cs});
        })()
    """

    private class Metrics(val height: Float, val breaks: List<Float>, val cuts: List<Float>)

    private fun parseMetrics(raw: String?): Metrics {
        return try {
            val str = JSONTokener(raw ?: "null").nextValue() as? String ?: return Metrics(0f, emptyList(), emptyList())
            val o = JSONObject(str)
            val b = o.optJSONArray("b")
            val c = o.optJSONArray("c")
            Metrics(
                o.optDouble("h", 0.0).toFloat(),
                (0 until (b?.length() ?: 0)).map { b!!.getDouble(it).toFloat() },
                (0 until (c?.length() ?: 0)).map { c!!.getDouble(it).toFloat() },
            )
        } catch (e: Exception) {
            Metrics(0f, emptyList(), emptyList())
        }
    }

    /** 计算分页切片（CSS px）：强制分页符优先，其次在段落 / 表格行边界处断开，避免切断文字 */
    private fun computeSlices(total: Float, pageH: Float, breaks: List<Float>, cuts: List<Float>): List<Pair<Float, Float>> {
        val res = ArrayList<Pair<Float, Float>>()
        val forced = breaks.filter { it > 1f && it < total - 1f }.sorted()
        val cutList = cuts.sorted()
        var y = 0f
        while (y < total - 1f && res.size < MAX_HTML_PAGES) {
            var end = y + pageH
            val nextBreak = forced.firstOrNull { it > y + 1f }
            if (nextBreak != null && nextBreak <= end) {
                end = nextBreak
            } else if (end < total) {
                val cand = cutList.lastOrNull { it <= end && it >= y + pageH * 0.5f }
                if (cand != null) end = cand
            } else {
                end = total
            }
            if (end <= y + 1f) end = min(total, y + pageH)
            res += y to end
            y = end
        }
        return res
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun renderHtmlToPages(context: Context, doc: HtmlDoc, baseDir: File, onPage: suspend (Bitmap) -> Unit): Int {
        val landscape = doc.landscape
        val pageCssW = if (landscape) 1123f else 794f
        val pageCssH = if (landscape) 794f else 1123f
        val m = doc.margins
        val contentCssW = pageCssW - m.left - m.right
        val contentCssH = pageCssH - m.top - m.bottom
        val pagePxW = if (landscape) PAGE_PX_LONG else PAGE_PX_SHORT
        val pagePxH = if (landscape) PAGE_PX_SHORT else PAGE_PX_LONG
        val s = pagePxW / pageCssW
        val density = context.resources.displayMetrics.density
        val viewW = max(100, (contentCssW * density).roundToInt())
        val initH = max(100, (contentCssH * density).roundToInt())

        val web = withContext(Dispatchers.Main) {
            if (!slowDrawEnabled) {
                try { WebView.enableSlowWholeDocumentDraw() } catch (_: Throwable) {}
                slowDrawEnabled = true
            }
            WebView(context.applicationContext).apply {
                setBackgroundColor(Color.WHITE)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.javaScriptEnabled = true
                settings.allowFileAccess = true
                settings.blockNetworkLoads = true
                settings.textZoom = 100
                settings.useWideViewPort = false
                settings.loadWithOverviewMode = false
                measure(
                    View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(initH, View.MeasureSpec.EXACTLY)
                )
                layout(0, 0, viewW, initH)
            }
        }
        try {
            withTimeout(30_000) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val done = AtomicBoolean(false)
                        web.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (done.compareAndSet(false, true) && cont.isActive) cont.resume(Unit)
                            }
                        }
                        web.loadDataWithBaseURL("file://${baseDir.absolutePath}/", doc.html, "text/html", "UTF-8", null)
                    }
                }
            }
            delay(400)
            val raw = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { cont ->
                    web.evaluateJavascript(METRICS_JS.trimIndent()) { r -> if (cont.isActive) cont.resume(r) }
                }
            }
            val metrics = parseMetrics(raw)
            val totalCss = max(1f, metrics.height)
            val viewH = max(initH, (totalCss * density).roundToInt() + 2)
            withContext(Dispatchers.Main) {
                web.measure(
                    View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
                )
                web.layout(0, 0, viewW, viewH)
            }
            delay(400)
            val slices = computeSlices(totalCss, contentCssH, metrics.breaks, metrics.cuts)
            var count = 0
            for ((y0, y1) in slices) {
                val bmp = Bitmap.createBitmap(pagePxW, pagePxH, Bitmap.Config.ARGB_8888)
                withContext(Dispatchers.Main) {
                    val c = Canvas(bmp)
                    c.drawColor(Color.WHITE)
                    c.save()
                    c.translate(m.left * s, m.top * s)
                    c.clipRect(0f, 0f, contentCssW * s, (y1 - y0) * s)
                    val k = s / density
                    c.scale(k, k)
                    c.translate(0f, -y0 * density)
                    web.draw(c)
                    c.restore()
                }
                onPage(bmp)
                count++
            }
            return count
        } finally {
            withContext(Dispatchers.Main) {
                web.stopLoading()
                web.destroy()
            }
        }
    }
}
