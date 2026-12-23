package com.purescan.pro.utils

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 离线 OCR（ML Kit 中文识别 v2，bundled 模型，纯本地）+ 坐标聚类表格还原
 * + 纯 Kotlin 轻量级 OOXML（ZIP + XML）生成器：.docx / .xlsx / 带 BOM 的 .csv。
 * 严格不依赖 Apache POI。
 */
object OcrAndOfficeExportUtils {

    data class OcrLine(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val block: Int,
    ) {
        val cy get() = (top + bottom) / 2f
        val height get() = max(1, bottom - top)
    }

    data class OcrPage(val text: String, val lines: List<OcrLine>, val angles: List<Pair<Float, Int>> = emptyList()) {
        /** 要把页面顺时针再转多少度文字才是正的（0/90/180/270）；拿不准时返回 0 */
        fun uprightTurn(): Int {
            val total = angles.sumOf { it.second }
            if (total < 20) return 0
            val votes = IntArray(4)
            for ((deg, weight) in angles) votes[(((deg / 90f).roundToInt() % 4) + 4) % 4] += weight
            val best = votes.indices.maxByOrNull { votes[it] } ?: 0
            return if (best != 0 && votes[best] > total * 0.7) (4 - best) * 90 else 0
        }
    }

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /** 识别一张（已转正的）位图 */
    suspend fun recognize(bitmap: Bitmap): OcrPage = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { r ->
                val lines = ArrayList<OcrLine>()
                val angles = ArrayList<Pair<Float, Int>>()
                r.textBlocks.forEachIndexed { bi, block ->
                    for (line in block.lines) {
                        val box = line.boundingBox ?: continue
                        lines += OcrLine(line.text, box.left, box.top, box.right, box.bottom, bi)
                        if (line.text.length >= 3) angles += line.angle to line.text.length
                    }
                }
                if (cont.isActive) cont.resume(OcrPage(r.text, lines, angles))
            }
            .addOnFailureListener { e -> if (cont.isActive) cont.resumeWithException(e) }
    }

    // ------------------------------------------------------------------
    // OCR 结果序列化（存数据库，导出 Excel 时无需重复识别）
    // ------------------------------------------------------------------

    fun linesToJson(lines: List<OcrLine>): String {
        val arr = JSONArray()
        for (l in lines) {
            arr.put(JSONObject().apply {
                put("t", l.text); put("l", l.left); put("tp", l.top); put("r", l.right); put("b", l.bottom); put("k", l.block)
            })
        }
        return arr.toString()
    }

    fun jsonToLines(json: String?): List<OcrLine> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                OcrLine(o.optString("t"), o.optInt("l"), o.optInt("tp"), o.optInt("r"), o.optInt("b"), o.optInt("k"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun isCjk(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0xFF00..0xFFEF

    /** 按文本块合并成段落（中文行间不加空格） */
    fun paragraphs(lines: List<OcrLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val byBlock = lines.groupBy { it.block }.values.sortedBy { blk -> blk.minOf { it.top } }
        return byBlock.map { blk ->
            val sb = StringBuilder()
            for (l in blk.sortedBy { it.top }) {
                if (sb.isNotEmpty()) {
                    val last = sb.last()
                    val first = l.text.firstOrNull() ?: ' '
                    if (!(isCjk(last) || isCjk(first))) sb.append(' ')
                }
                sb.append(l.text)
            }
            sb.toString()
        }.filter { it.isNotBlank() }
    }

    // ------------------------------------------------------------------
    // 表格行列还原：按 y 中心聚类成行，按左边界聚类成列锚点
    // ------------------------------------------------------------------

    fun buildTable(lines: List<OcrLine>): List<List<String>> {
        if (lines.isEmpty()) return emptyList()
        val hs = lines.map { it.height }.sorted()
        val hm = hs[hs.size / 2].toFloat()

        // 1) 行聚类
        val sorted = lines.sortedBy { it.cy }
        val rows = ArrayList<MutableList<OcrLine>>()
        var rowCenter = -1e9f
        for (l in sorted) {
            if (rows.isEmpty() || abs(l.cy - rowCenter) > hm * 0.6f) {
                rows += mutableListOf(l)
                rowCenter = l.cy
            } else {
                val row = rows.last()
                row += l
                rowCenter = row.map { it.cy }.average().toFloat()
            }
        }
        rows.forEach { r -> r.sortBy { it.left } }

        // 2) 列锚点聚类（左边界）
        val lefts = lines.map { it.left }.sorted()
        val tol = max(hm * 1.2f, 12f)
        val anchors = ArrayList<Float>()
        var groupSum = 0f
        var groupCnt = 0
        var last = Float.NaN
        for (x in lefts) {
            if (groupCnt > 0 && x - last > tol) {
                anchors += groupSum / groupCnt
                groupSum = 0f
                groupCnt = 0
            }
            groupSum += x
            groupCnt++
            last = x.toFloat()
        }
        if (groupCnt > 0) anchors += groupSum / groupCnt
        // 列太多说明不是规则表格，合并相近锚点
        while (anchors.size > 40) {
            var bi = 0
            var bd = Float.MAX_VALUE
            for (i in 0 until anchors.size - 1) {
                val d = anchors[i + 1] - anchors[i]
                if (d < bd) { bd = d; bi = i }
            }
            anchors[bi] = (anchors[bi] + anchors[bi + 1]) / 2f
            anchors.removeAt(bi + 1)
        }

        // 3) 落格
        return rows.map { row ->
            val cells = Array(anchors.size) { StringBuilder() }
            for (l in row) {
                var idx = 0
                var best = Float.MAX_VALUE
                for (i in anchors.indices) {
                    val d = abs(anchors[i] - l.left)
                    if (d < best) { best = d; idx = i }
                }
                if (cells[idx].isNotEmpty()) cells[idx].append(' ')
                cells[idx].append(l.text)
            }
            val list = cells.map { it.toString() }
            // 去掉行尾空列
            val lastNonEmpty = list.indexOfLast { it.isNotEmpty() }
            list.subList(0, lastNonEmpty + 1)
        }.filter { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------
    // XML 工具
    // ------------------------------------------------------------------

    /** XML 转义并去除 XML 1.0 非法字符 */
    fun xmlEscape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            val c = ch.code
            val legal = c == 0x9 || c == 0xA || c == 0xD || (c in 0x20..0xD7FF) || (c in 0xE000..0xFFFD) || Character.isSurrogate(ch)
            if (!legal) continue
            when (ch) {
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '&' -> sb.append("&amp;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun ZipOutputStream.putText(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    private const val NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val NS_PIC = "http://schemas.openxmlformats.org/drawingml/2006/picture"

    private fun docxStyles() = XML_HEAD + """<w:styles xmlns:w="$NS_W"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="宋体" w:cs="Times New Roman"/><w:sz w:val="22"/><w:szCs w:val="22"/><w:lang w:val="en-US" w:eastAsia="zh-CN"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="80" w:line="300" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:qFormat/><w:pPr><w:jc w:val="center"/><w:spacing w:before="120" w:after="120"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style></w:styles>"""

    private fun docxContentTypes(withJpeg: Boolean) = XML_HEAD +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        (if (withJpeg) "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" else "") +
        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "</Types>"

    private val ROOT_RELS_DOCX = XML_HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
        "</Relationships>"

    private const val SECT_PR_A4 =
        "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"567\" w:footer=\"567\" w:gutter=\"0\"/></w:sectPr>"

    private const val SECT_PR_A4_TIGHT =
        "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"360\" w:right=\"360\" w:bottom=\"360\" w:left=\"360\" w:header=\"0\" w:footer=\"0\" w:gutter=\"0\"/></w:sectPr>"

    private fun textRun(text: String) = "<w:r><w:t xml:space=\"preserve\">${xmlEscape(text)}</w:t></w:r>"

    // ------------------------------------------------------------------
    // Word：可编辑文字版
    // ------------------------------------------------------------------

    /**
     * @param pages 每页的段落列表
     */
    fun writeDocxText(out: File, title: String, pages: List<List<String>>) {
        val body = StringBuilder()
        body.append("<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr>").append(textRun(title)).append("</w:p>")
        pages.forEachIndexed { pi, paras ->
            var first = true
            val list = paras.ifEmpty { listOf("") }
            for (para in list) {
                body.append("<w:p>")
                if (first && pi > 0) body.append("<w:pPr><w:pageBreakBefore/></w:pPr>")
                first = false
                // 段落内换行
                val parts = para.split('\n')
                parts.forEachIndexed { i, part ->
                    if (i > 0) body.append("<w:r><w:br/></w:r>")
                    body.append(textRun(part))
                }
                body.append("</w:p>")
            }
        }
        val doc = XML_HEAD + "<w:document xmlns:w=\"$NS_W\" xmlns:r=\"$NS_R\"><w:body>" + body + SECT_PR_A4 + "</w:body></w:document>"
        val rels = XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
            "</Relationships>"
        out.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { z ->
            z.putText("[Content_Types].xml", docxContentTypes(false))
            z.putText("_rels/.rels", ROOT_RELS_DOCX)
            z.putText("word/_rels/document.xml.rels", rels)
            z.putText("word/styles.xml", docxStyles())
            z.putText("word/document.xml", doc)
        }
    }

    // ------------------------------------------------------------------
    // Word：高清图文版（每页一张扫描图，按 A4 嵌入）— 流式写入，防 OOM
    // ------------------------------------------------------------------

    /**
     * @param provider 返回第 i 页（已旋转好的）位图；本函数写入后负责回收
     */
    suspend fun writeDocxImages(
        out: File,
        pageCount: Int,
        provider: suspend (Int) -> Bitmap?,
        jpegQuality: Int = 85,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ) {
        // A4 去掉 0.635cm 边距后的可用区域（EMU）
        val emuPerTwip = 635L
        val maxW = (11906L - 720L) * emuPerTwip
        val maxH = ((16838L - 720L) * emuPerTwip * 0.96).toLong()
        val body = StringBuilder()
        val rels = StringBuilder()
        out.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { z ->
            var imgIndex = 0
            for (i in 0 until pageCount) {
                val bmp = provider(i) ?: continue
                imgIndex++
                val name = "image$imgIndex.jpeg"
                z.putNextEntry(ZipEntry("word/media/$name"))
                bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, z)
                z.closeEntry()
                val ratio = min(maxW.toDouble() / bmp.width, maxH.toDouble() / bmp.height)
                val cx = (bmp.width * ratio).roundToLong()
                val cy = (bmp.height * ratio).roundToLong()
                bmp.recycle()
                val rid = "rIdImg$imgIndex"
                rels.append("<Relationship Id=\"$rid\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/$name\"/>")
                body.append("<w:p><w:pPr>")
                if (imgIndex > 1) body.append("<w:pageBreakBefore/>")
                body.append("<w:spacing w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/><w:jc w:val=\"center\"/></w:pPr>")
                body.append("<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
                body.append("<wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$imgIndex\" name=\"Picture $imgIndex\"/>")
                body.append("<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>")
                body.append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic>")
                body.append("<pic:nvPicPr><pic:cNvPr id=\"$imgIndex\" name=\"$name\"/><pic:cNvPicPr/></pic:nvPicPr>")
                body.append("<pic:blipFill><a:blip r:embed=\"$rid\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                body.append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>")
                body.append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")
                onProgress(i + 1, pageCount)
            }
            if (imgIndex == 0) body.append("<w:p/>")
            val doc = XML_HEAD + "<w:document xmlns:w=\"$NS_W\" xmlns:r=\"$NS_R\" xmlns:wp=\"$NS_WP\" xmlns:a=\"$NS_A\" xmlns:pic=\"$NS_PIC\"><w:body>" +
                body + SECT_PR_A4_TIGHT + "</w:body></w:document>"
            val docRels = XML_HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
                rels + "</Relationships>"
            z.putText("[Content_Types].xml", docxContentTypes(true))
            z.putText("_rels/.rels", ROOT_RELS_DOCX)
            z.putText("word/_rels/document.xml.rels", docRels)
            z.putText("word/styles.xml", docxStyles())
            z.putText("word/document.xml", doc)
        }
    }

    // ------------------------------------------------------------------
    // Excel (.xlsx)
    // ------------------------------------------------------------------

    private fun colName(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.insert(0, ('A' + r))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    private val NUMBER_RE = Regex("^-?(0|[1-9]\\d{0,13})(\\.\\d{1,6})?$")

    private fun sheetName(raw: String, used: MutableSet<String>): String {
        var s = raw.replace(Regex("[\\[\\]:*?/\\\\]"), "_").take(28).ifBlank { "Sheet" }
        var k = 2
        val base = s
        while (!used.add(s.lowercase())) s = "${base.take(25)}_${k++}"
        return s
    }

    /**
     * @param sheets (名称, 行数据)
     */
    fun writeXlsx(out: File, sheets: List<Pair<String, List<List<String>>>>) {
        val list = sheets.ifEmpty { listOf("Sheet1" to emptyList()) }
        val used = HashSet<String>()
        val names = list.map { sheetName(it.first, used) }
        out.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { z ->
            val ct = StringBuilder(XML_HEAD)
            ct.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
            ct.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
            ct.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
            ct.append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
            ct.append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>")
            list.indices.forEach {
                ct.append("<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
            }
            ct.append("</Types>")
            z.putText("[Content_Types].xml", ct.toString())

            z.putText(
                "_rels/.rels", XML_HEAD +
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
                    "</Relationships>"
            )

            val wb = StringBuilder(XML_HEAD)
            wb.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"$NS_R\"><sheets>")
            names.forEachIndexed { i, n -> wb.append("<sheet name=\"${xmlEscape(n)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>") }
            wb.append("</sheets></workbook>")
            z.putText("xl/workbook.xml", wb.toString())

            val wbRels = StringBuilder(XML_HEAD)
            wbRels.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
            list.indices.forEach {
                wbRels.append("<Relationship Id=\"rId${it + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>")
            }
            wbRels.append("<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>")
            wbRels.append("</Relationships>")
            z.putText("xl/_rels/workbook.xml.rels", wbRels.toString())

            z.putText(
                "xl/styles.xml", XML_HEAD +
                    "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
                    "<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"宋体\"/><family val=\"2\"/><charset val=\"134\"/></font></fonts>" +
                    "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
                    "<borders count=\"2\"><border><left/><right/><top/><bottom/><diagonal/></border>" +
                    "<border><left style=\"thin\"><color auto=\"1\"/></left><right style=\"thin\"><color auto=\"1\"/></right><top style=\"thin\"><color auto=\"1\"/></top><bottom style=\"thin\"><color auto=\"1\"/></bottom><diagonal/></border></borders>" +
                    "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                    "<cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
                    "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\"><alignment vertical=\"center\" wrapText=\"1\"/></xf></cellXfs>" +
                    "<cellStyles count=\"1\"><cellStyle name=\"常规\" xfId=\"0\" builtinId=\"0\"/></cellStyles>" +
                    "</styleSheet>"
            )

            list.forEachIndexed { si, (_, rows) ->
                val maxCols = rows.maxOfOrNull { it.size } ?: 0
                val sb = StringBuilder(XML_HEAD)
                sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"$NS_R\">")
                if (maxCols > 0) {
                    sb.append("<cols>")
                    for (c in 0 until maxCols) {
                        val maxLen = rows.maxOf { r -> r.getOrNull(c)?.let { s -> s.fold(0) { acc, ch -> acc + if (isCjk(ch)) 2 else 1 } } ?: 0 }
                        val width = (maxLen + 2).coerceIn(6, 60)
                        sb.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"$width\" customWidth=\"1\"/>")
                    }
                    sb.append("</cols>")
                }
                sb.append("<sheetData>")
                rows.forEachIndexed { ri, row ->
                    sb.append("<row r=\"${ri + 1}\">")
                    row.forEachIndexed { ci, v ->
                        val ref = colName(ci) + (ri + 1)
                        val t = v.trim()
                        if (t.isNotEmpty() && NUMBER_RE.matches(t)) {
                            sb.append("<c r=\"$ref\" s=\"1\"><v>$t</v></c>")
                        } else {
                            sb.append("<c r=\"$ref\" s=\"1\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xmlEscape(v)}</t></is></c>")
                        }
                    }
                    sb.append("</row>")
                }
                sb.append("</sheetData>")
                sb.append("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/>")
                sb.append("</worksheet>")
                z.putText("xl/worksheets/sheet${si + 1}.xml", sb.toString())
            }
        }
    }

    /** UTF-8 BOM 的 CSV（WPS / Excel 打开不乱码） */
    fun writeCsv(out: File, rows: List<List<String>>) {
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { fos ->
            fos.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            OutputStreamWriter(fos, Charsets.UTF_8).use { w ->
                for (row in rows) {
                    w.write(row.joinToString(",") { cell ->
                        val needQuote = cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
                            (cell.length > 11 && cell.all { it.isDigit() }) // 长数字（身份证/发票号）防科学计数
                        val c = cell.replace("\"", "\"\"")
                        if (cell.length > 11 && cell.all { it.isDigit() }) "\"\t$c\"" else if (needQuote) "\"$c\"" else c
                    })
                    w.write("\r\n")
                }
            }
        }
    }

    /** 方便 UI 层估算文件大小 */
    fun bitmapJpegSize(b: Bitmap, q: Int): Int {
        val bos = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, q, bos)
        return bos.size()
    }
}
