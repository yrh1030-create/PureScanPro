package com.purescan.pro.utils

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Word（.docx）-> 可分页的 HTML，尽量照着 Word 自己的排法来：
 *  - 样式按“文档默认 → 表格样式 → 段落样式（含继承）→ 编号 → 字符样式 → 直接格式”逐层叠加；
 *  - 段落：缩进、段前段后、行距（含中文文档网格）、边框底纹、制表位（目录的点线页码）、自动编号；
 *  - 表格：列宽、合并、逐边框线、底色、单元格边距、垂直居中、跨页重复表头；
 *  - 页眉页脚和页码、分节横竖混排、图片（嵌入 / 浮动 / 裁剪）、文本框、脚注。
 * 分页和页眉页脚的摆放在 [PagedHtml] 里完成。
 */
class DocxToHtml private constructor(private val zip: ZipFile, private val mediaDir: File) {

    companion object {
        fun convert(docx: File, mediaDir: File): List<PageHtml> {
            mediaDir.mkdirs()
            return ZipFile(docx).use { DocxToHtml(it, mediaDir).run() }
        }

        private const val CSS = """
            .p{position:relative;white-space:pre-wrap;word-wrap:break-word;overflow-wrap:break-word;line-break:strict;text-autospace:no-autospace;}
            .p span{line-height:0;}
            .tab{display:inline-block;white-space:pre;}
            .box{line-height:normal;text-indent:0;text-align:left;white-space:normal;}
            .box .p{white-space:pre-wrap;}
            table{border-collapse:collapse;table-layout:fixed;}
            td{padding:0;}
            img{border:0;}
            .crop{display:inline-block;overflow:hidden;position:relative;}
            .fl{position:absolute;}
        """

        private val WINGDINGS = mapOf(
            0x6C to "●", 0x6E to "■", 0x6F to "□", 0x71 to "❑", 0x72 to "❒", 0x75 to "◆", 0x76 to "❖", 0x77 to "⬥", 0x9F to "•",
            0xA1 to "○", 0xA3 to "□", 0xA7 to "▪", 0xA8 to "□", 0xAB to "★", 0xD8 to "➢", 0xE0 to "→", 0xE8 to "➔", 0xF0 to "⇨",
            0xFB to "✗", 0xFC to "✓", 0xFD to "☒", 0xFE to "☑", 0x4A to "☺", 0x46 to "☞", 0x28 to "☎", 0x2A to "✉",
        )
        private val WINGDINGS2 = mapOf(0x4F to "✗", 0x50 to "✓", 0x51 to "☒", 0x52 to "☑", 0x53 to "☒", 0x54 to "☒", 0xA3 to "□", 0x97 to "●", 0xA1 to "■")
        private val SYMBOL = mapOf(
            0xB7 to "•", 0xB0 to "°", 0xB1 to "±", 0xB3 to "≥", 0xA3 to "≤", 0xB4 to "×", 0xB8 to "÷", 0xB9 to "≠", 0xD6 to "√", 0x61 to "α",
            0x62 to "β", 0x67 to "γ", 0x64 to "δ", 0x6C to "λ", 0x6D to "μ", 0x70 to "π", 0x71 to "θ", 0x66 to "φ", 0x73 to "σ",
            0x44 to "Δ", 0x53 to "Σ", 0x57 to "Ω", 0xA8 to "◆", 0xAE to "→", 0xDE to "⇒", 0xA5 to "∞",
        )

        private fun isCjk(c: Char) = c in '\u2E80'..'\u9FFF' || c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFFEF'
        private val TEXTUAL = setOf("w:t", "m:t", "w:instrText", "wp:posOffset", "wp:align")
        private const val SHARED_MARKS = "“”‘’…—·"

        // ---------------- 编号 ----------------

        private const val CN = "〇一二三四五六七八九"

        fun chinese(n: Int): String {
            if (n <= 0 || n > 9999) return n.toString()
            val unit = listOf("", "十", "百", "千")
            val s = n.toString()
            val sb = StringBuilder()
            var zero = false
            s.forEachIndexed { i, ch ->
                val d = ch - '0'
                if (d == 0) zero = true
                else {
                    if (zero && sb.isNotEmpty()) sb.append('零')
                    zero = false
                    sb.append(CN[d]).append(unit[s.length - 1 - i])
                }
            }
            return if (n in 10..19) sb.substring(1) else sb.toString()
        }

        fun roman(n: Int): String {
            if (n <= 0 || n > 3999) return n.toString()
            val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            val sb = StringBuilder()
            var k = n
            for (i in v.indices) while (k >= v[i]) { sb.append(s[i]); k -= v[i] }
            return sb.toString()
        }

        fun number(n: Int, fmt: String?): String = when (fmt) {
            "none" -> ""
            "upperLetter" -> if (n > 0) ('A' + (n - 1) % 26).toString().repeat((n - 1) / 26 + 1) else ""
            "lowerLetter" -> if (n > 0) ('a' + (n - 1) % 26).toString().repeat((n - 1) / 26 + 1) else ""
            "upperRoman" -> roman(n)
            "lowerRoman" -> roman(n).lowercase(Locale.ROOT)
            "decimalZero" -> if (n in 0..9) "0$n" else "$n"
            "chineseCounting", "chineseCountingThousand", "japaneseCounting", "ideographDigital", "taiwaneseCounting", "taiwaneseCountingThousand" -> chinese(n)
            "chineseLegalSimplified", "ideographLegalTraditional" ->
                chinese(n).map { c -> "壹贰叁肆伍陆柒捌玖".getOrNull("一二三四五六七八九".indexOf(c)) ?: when (c) { '十' -> '拾'; '百' -> '佰'; '千' -> '仟'; else -> c } }.joinToString("")
            "ideographTraditional" -> "甲乙丙丁戊己庚辛壬癸".getOrNull(n - 1)?.toString() ?: "$n"
            "ideographZodiac" -> "子丑寅卯辰巳午未申酉戌亥".getOrNull(n - 1)?.toString() ?: "$n"
            "decimalEnclosedCircle", "decimalEnclosedCircleChinese" -> if (n in 1..20) ('①' + (n - 1)).toString() else "$n"
            "decimalEnclosedParen" -> "($n)"
            "ideographEnclosedCircle" -> if (n in 1..10) ('㈠' + (n - 1)).toString() else chinese(n)
            "decimalFullWidth", "decimalFullWidth2" -> "$n".map { '０' + (it - '0') }.joinToString("")
            "numberInDash" -> "- $n -"
            else -> n.toString()
        }
    }

    // =====================================================================
    // XML 小树
    // =====================================================================

    private class Node(val name: String, val attrs: Map<String, String>) {
        val kids = ArrayList<Node>(2)
        var text: String = ""
        operator fun get(a: String): String? = attrs[a]
        fun child(n: String): Node? = kids.firstOrNull { it.name == n }
        fun path(vararg ns: String): Node? = ns.fold(this as Node?) { x, n -> x?.child(n) }
        fun all(n: String): List<Node> = kids.filter { it.name == n }
        fun find(n: String): Node? {
            for (k in kids) { if (k.name == n) return k; k.find(n)?.let { return it } }
            return null
        }
        val v: String? get() = attrs["w:val"]
        val on: Boolean get() = v.let { it == null || it != "0" && it != "false" && it != "off" && it != "none" }
        fun int(a: String): Float? = attrs[a]?.toFloatOrNull()
    }

    private fun parse(ins: InputStream): Node {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(ins, "UTF-8")
        val root = Node("#", emptyMap())
        val stack = arrayListOf(root)
        while (true) {
            when (p.next()) {
                XmlPullParser.START_TAG -> {
                    val n = p.attributeCount
                    val a = if (n == 0) emptyMap() else HashMap<String, String>(n * 2).also { m -> for (i in 0 until n) m[p.getAttributeName(i)] = p.getAttributeValue(i) }
                    val node = Node(p.name.intern(), a)
                    stack.last().kids += node
                    stack += node
                    if (stack.size > 400) throw IOException("文档结构过深")
                }
                XmlPullParser.TEXT -> stack.last().let { if (it.name in TEXTUAL) it.text += p.text }
                XmlPullParser.END_TAG -> stack.removeAt(stack.size - 1)
                XmlPullParser.END_DOCUMENT -> return root.kids.firstOrNull() ?: throw IOException("文档是空的")
            }
        }
    }

    private fun part(path: String): Node? = zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { parse(it) } }

    private fun rels(path: String): Map<String, String> {
        val name = path.substringAfterLast('/')
        val dir = path.substringBeforeLast('/')
        return part("$dir/_rels/$name.rels")?.kids?.filter { it["TargetMode"] != "External" }
            ?.mapNotNull { r -> r["Id"]?.let { id -> r["Target"]?.let { id to it } } }?.toMap() ?: emptyMap()
    }

    private fun resolve(target: String): String {
        if (target.startsWith("/")) return target.drop(1)
        val out = ArrayList<String>()
        for (s in "word/$target".split('/')) when (s) {
            "", "." -> {}
            ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
            else -> out += s
        }
        return out.joinToString("/")
    }

    // =====================================================================
    // 属性叠加
    // =====================================================================

    /** 同名元素后来的盖掉先来的；字体、间距、缩进按单个属性叠加 */
    private class Props(val m: HashMap<String, Node> = HashMap()) {
        operator fun get(n: String): Node? = m[n]
        fun copy() = Props(HashMap(m))
        fun add(n: Node?): Props {
            n?.kids?.forEach { k ->
                val old = m[k.name]
                m[k.name] = if (old != null && k.name in MERGED) Node(k.name, HashMap(old.attrs).also { a -> k.attrs.keys.forEach { key -> CLEARS[key]?.forEach { c -> a.remove(c) } }; a.putAll(k.attrs) }) else k
            }
            return this
        }
        fun add(o: Props?): Props {
            if (o != null) { val holder = Node("", emptyMap()); holder.kids.addAll(o.m.values); add(holder) }
            return this
        }
        fun on(n: String) = m[n]?.on ?: false

        companion object {
            private val MERGED = setOf("w:rFonts", "w:spacing", "w:ind")
            private val CLEARS = mapOf(
                "w:ascii" to listOf("w:asciiTheme"), "w:asciiTheme" to listOf("w:ascii"),
                "w:hAnsi" to listOf("w:hAnsiTheme"), "w:hAnsiTheme" to listOf("w:hAnsi"),
                "w:eastAsia" to listOf("w:eastAsiaTheme"), "w:eastAsiaTheme" to listOf("w:eastAsia"),
                "w:firstLine" to listOf("w:hanging", "w:hangingChars", "w:firstLineChars"), "w:hanging" to listOf("w:firstLine", "w:firstLineChars", "w:hangingChars"),
                "w:firstLineChars" to listOf("w:hanging", "w:hangingChars"), "w:hangingChars" to listOf("w:firstLine", "w:firstLineChars"),
                "w:left" to listOf("w:start", "w:leftChars"), "w:start" to listOf("w:left", "w:leftChars"),
                "w:right" to listOf("w:end", "w:rightChars"), "w:end" to listOf("w:right", "w:rightChars"),
                "w:before" to listOf("w:beforeLines", "w:beforeAutospacing"), "w:after" to listOf("w:afterLines", "w:afterAutospacing"),
                "w:line" to listOf("w:lineRule"),
            )
        }
    }

    private class Style(val node: Node) {
        val type = node["w:type"] ?: "paragraph"
        var p: Props? = null
        var r: Props? = null
        var busy = false
    }

    private val styles = HashMap<String, Style>()
    private var defaultPara: String? = null
    private var defaultTable: String? = null
    private val baseP = Props()
    private val baseR = Props()

    private fun loadStyles() {
        val root = part("word/styles.xml") ?: return
        baseP.add(root.path("w:docDefaults", "w:pPrDefault", "w:pPr"))
        baseR.add(root.path("w:docDefaults", "w:rPrDefault", "w:rPr"))
        for (s in root.all("w:style")) {
            val id = s["w:styleId"] ?: continue
            styles[id] = Style(s)
            if (s["w:default"].let { it == "1" || it == "true" }) when (s["w:type"]) {
                "paragraph" -> defaultPara = id
                "table" -> defaultTable = id
            }
        }
    }

    private fun styled(id: String?): Style? {
        val s = styles[id ?: return null] ?: return null
        if (s.p != null || s.busy) return s
        s.busy = true
        val base = s.node.child("w:basedOn")?.v?.let { styled(it) }
        s.p = (base?.p?.copy() ?: Props()).add(s.node.child("w:pPr"))
        s.r = (base?.r?.copy() ?: Props()).add(s.node.child("w:rPr"))
        s.busy = false
        return s
    }

    /** 表格样式从最底层祖先排到自己 */
    private fun tableChain(id: String?): List<Node> {
        val out = ArrayList<Node>()
        var cur = id
        while (cur != null && out.size < 12) {
            val n = styles[cur]?.node ?: break
            out.add(0, n)
            cur = n.child("w:basedOn")?.v
        }
        return out
    }

    // =====================================================================
    // 字体
    // =====================================================================

    private val theme = HashMap<String, String>()

    private fun loadTheme() {
        val fs = part("word/theme/theme1.xml")?.find("a:fontScheme") ?: return
        for ((tag, key) in listOf("a:majorFont" to "major", "a:minorFont" to "minor")) {
            val f = fs.child(tag) ?: continue
            f.child("a:latin")?.get("typeface")?.let { theme[key + "L"] = it }
            val ea = f.child("a:ea")?.get("typeface")?.takeIf { it.isNotBlank() } ?: f.all("a:font").firstOrNull { it["script"] == "Hans" }?.get("typeface")
            ea?.let { theme[key + "E"] = it }
        }
    }

    private fun themeFont(v: String?): String? {
        if (v == null) return null
        return theme[(if (v.startsWith("major")) "major" else "minor") + if (v.contains("EastAsia")) "E" else "L"]
    }

    private class Face(val css: String, val serif: Boolean, val line: Float)

    /** 手机上多半没有 Windows 字体：宋、仿宋、楷归到衬线体，黑体、雅黑、等线归到无衬线体。line 是 Word 里单倍行距相对字号的倍数 */
    private fun face(name: String?, eastAsia: Boolean): Face {
        val n = name?.trim().orEmpty()
        val low = n.lowercase(Locale.ROOT)
        fun has(vararg k: String) = k.any { low.contains(it) }
        val quoted = if (n.isEmpty()) "" else "'" + n.filter { it != '\'' && it != '"' && it != '\\' && it != '<' && it != ';' } + "',"
        val serifCn = "'SimSun','Songti SC','Noto Serif CJK SC','Source Han Serif SC',serif"
        val sansCn = "'Microsoft YaHei','PingFang SC','Noto Sans CJK SC','Source Han Sans SC',sans-serif"
        return when {
            has("雅黑", "yahei") -> Face(quoted + sansCn, false, 1.715f)
            has("等线", "dengxian") -> Face(quoted + sansCn, false, 1.36f)
            has("黑体", "simhei", "heiti", "黑_", "幼圆", "youyuan") -> Face(quoted + "'SimHei'," + sansCn, false, 1.3f)
            has("楷", "kaiti") -> Face(quoted + "'KaiTi','STKaiti'," + serifCn, true, 1.3f)
            has("仿宋", "fangsong") -> Face(quoted + "'FangSong','STFangsong'," + serifCn, true, 1.3f)
            has("宋", "simsun", "songti", "mincho", "ming") -> Face(quoted + serifCn, true, 1.3f)
            eastAsia -> Face(quoted + serifCn, true, 1.3f)
            has("calibri") -> Face("$quoted'Carlito',sans-serif", false, 1.22f)
            has("arial", "helvetica", "verdana", "tahoma", "segoe", "sans", "aptos", "century gothic", "trebuchet") -> Face(quoted + "sans-serif", false, 1.17f)
            has("courier", "consolas", "mono") -> Face(quoted + "monospace", false, 1.15f)
            else -> Face(quoted + "'Times New Roman',serif", true, 1.15f)
        }
    }

    private class Fonts(val latin: Face, val east: Face) {
        val css = latin.css.substringBeforeLast(',') + "," + east.css
    }

    private val fontCache = HashMap<String, Fonts>()

    private fun fonts(r: Props): Fonts {
        val f = r["w:rFonts"]
        val la = f?.get("w:ascii") ?: themeFont(f?.get("w:asciiTheme")) ?: f?.get("w:hAnsi") ?: themeFont(f?.get("w:hAnsiTheme")) ?: "Times New Roman"
        val ea = f?.get("w:eastAsia") ?: themeFont(f?.get("w:eastAsiaTheme")) ?: "宋体"
        return fontCache.getOrPut("$la|$ea") {
            // 西文位置填的就是中文字体（常见于国内文档）
            val cjkName = la.any { isCjk(it) } || la.lowercase(Locale.ROOT).let { l -> l.startsWith("sim") || l.contains("yahei") || l.contains("fangsong") || l.contains("kaiti") }
            Fonts(face(la, cjkName), face(ea, true))
        }
    }

    private fun size(r: Props) = r["w:sz"]?.v?.toFloatOrNull()?.div(2f) ?: 10f

    // =====================================================================
    // 编号
    // =====================================================================

    private class Num(val abs: String, val levels: Map<Int, Node>, val starts: Map<Int, Int>)

    private val nums = HashMap<String, Num>()
    private val counters = HashMap<String, IntArray>()
    private val restarted = HashSet<String>()

    private fun loadNumbering() {
        val root = part("word/numbering.xml") ?: return
        val abs = root.all("w:abstractNum").associateBy { it["w:abstractNumId"] ?: "" }
        fun levels(n: Node): Map<Int, Node> = n.all("w:lvl").associateBy { it["w:ilvl"]?.toIntOrNull() ?: 0 }
        val byStyle = abs.values.mapNotNull { a -> a.child("w:styleLink")?.v?.let { it to a } }.toMap()
        for (n in root.all("w:num")) {
            val id = n["w:numId"] ?: continue
            val absId = n.child("w:abstractNumId")?.v ?: continue
            var a = abs[absId] ?: continue
            a.child("w:numStyleLink")?.v?.let { byStyle[it] }?.let { a = it }
            val lv = HashMap(levels(a))
            val starts = HashMap<Int, Int>()
            for (o in n.all("w:lvlOverride")) {
                val i = o["w:ilvl"]?.toIntOrNull() ?: continue
                o.child("w:lvl")?.let { lv[i] = it }
                o.child("w:startOverride")?.v?.toIntOrNull()?.let { starts[i] = it }
            }
            nums[id] = Num(a["w:abstractNumId"] ?: absId, lv, starts)
        }
    }

    private fun startOf(n: Num, l: Int) = n.starts[l] ?: n.levels[l]?.child("w:start")?.v?.toIntOrNull() ?: 1

    private fun nextNumber(id: String, n: Num, l: Int): String {
        val c = counters.getOrPut(n.abs) { IntArray(9) { Int.MIN_VALUE } }
        if (n.starts.isNotEmpty() && restarted.add(id)) for (i in n.starts.keys) if (i in 0..8) c[i] = Int.MIN_VALUE
        for (i in 0 until l) if (c[i] == Int.MIN_VALUE) c[i] = startOf(n, i)
        c[l] = if (c[l] == Int.MIN_VALUE) startOf(n, l) else c[l] + 1
        for (i in l + 1..8) c[i] = Int.MIN_VALUE
        val lvl = n.levels[l] ?: return ""
        val legal = lvl.child("w:isLgl")?.on ?: false
        return Regex("%([1-9])").replace(lvl.child("w:lvlText")?.v.orEmpty()) { m ->
            val i = m.groupValues[1].toInt() - 1
            val v = if (c[i] == Int.MIN_VALUE) startOf(n, i) else c[i]
            number(v, if (legal && i < l) "decimal" else n.levels[i]?.child("w:numFmt")?.v)
        }
    }

    private fun symbols(s: String, font: String?): String {
        val f = font?.lowercase(Locale.ROOT).orEmpty()
        val map = when {
            f.contains("wingdings 2") -> WINGDINGS2
            f.contains("wingdings") -> WINGDINGS
            f.contains("symbol") -> SYMBOL
            else -> null
        }
        return s.map { ch ->
            val code = if (ch.code in 0xF000..0xF0FF) ch.code - 0xF000 else ch.code
            when {
                map != null -> map[code] ?: if (ch.code in 0xF000..0xF0FF || map === WINGDINGS) "•" else ch.toString()
                ch.code in 0xE000..0xF8FF -> "•"
                else -> ch.toString()
            }
        }.joinToString("")
    }

    // =====================================================================
    // 样式类（同样的格式只写一遍）
    // =====================================================================

    private val classes = LinkedHashMap<String, String>()
    private fun cls(css: String): String = classes.getOrPut(css) { "c${classes.size}" }

    private fun px(twips: Float) = twips / 15f
    private fun n(v: Float): String = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    private fun hex(v: String?): String? = v?.takeIf { it.length == 6 && it.all { c -> c.isDigit() || c in 'a'..'f' || c in 'A'..'F' } }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) when (c) {
            '<' -> sb.append("&lt;"); '>' -> sb.append("&gt;"); '&' -> sb.append("&amp;"); '"' -> sb.append("&quot;")
            else -> if (c >= ' ' || c == '\t') sb.append(c)
        }
        return sb.toString()
    }

    private fun border(b: Node?): String? {
        val v = b?.v ?: return null
        if (v == "nil" || v == "none") return "0"
        val w = ((b.int("w:sz") ?: 4f) / 8f * 4f / 3f).coerceIn(0.7f, 8f)
        val st = when (v) {
            "double", "triple", "thinThickSmallGap", "thickThinSmallGap" -> "double"
            "dotted" -> "dotted"
            "dashed", "dashSmallGap", "dotDash", "dotDotDash" -> "dashed"
            else -> "solid"
        }
        return "${n(if (st == "double") max(3f, w * 3f) else w)}px $st #${hex(b["w:color"]) ?: "000"}"
    }

    private fun shade(s: Node?): String? {
        if (s == null) return null
        hex(s["w:fill"])?.let { return it }
        val pct = Regex("pct(\\d+)").matchEntire(s.v.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: return if (s.v == "solid") hex(s["w:color"]) ?: "000000" else null
        val g = 255 - pct * 255 / 100
        return String.format(Locale.US, "%02X%02X%02X", g, g, g)
    }

    private fun runCss(r: Props, f: Fonts): String {
        val s = StringBuilder("font-family:").append(f.css).append(";font-size:")
        val sz = size(r)
        val va = r["w:vertAlign"]?.v
        val sub = va == "superscript" || va == "subscript"
        s.append(n(if (sub) sz * 0.65f else sz)).append("pt;")
        if (sub) s.append(if (va == "superscript") "vertical-align:super;" else "vertical-align:sub;")
        if (r.on("w:b")) s.append("font-weight:bold;")
        if (r.on("w:i")) s.append("font-style:italic;")
        val u = r["w:u"]?.v?.takeIf { it != "none" }
        val strike = r.on("w:strike") || r.on("w:dstrike")
        if (u != null || strike) {
            s.append("text-decoration:").append(if (u != null) "underline" else "").append(if (strike) " line-through" else "").append(';')
            when (u) {
                "double" -> s.append("text-decoration-style:double;")
                "wave", "wavyHeavy", "wavyDouble" -> s.append("text-decoration-style:wavy;")
                "dotted", "dottedHeavy" -> s.append("text-decoration-style:dotted;")
                "dash", "dashLong", "dashedHeavy", "dotDash", "dotDotDash" -> s.append("text-decoration-style:dashed;")
            }
            s.append("text-underline-position:under;text-decoration-skip-ink:none;text-decoration-thickness:0.05em;")
        }
        hex(r["w:color"]?.v)?.let { s.append("color:#").append(it).append(';') }
        val hl = when (val h = r["w:highlight"]?.v) {
            null, "none" -> shade(r["w:shd"])?.let { "#$it" }
            "darkYellow" -> "#808000"
            else -> h.lowercase(Locale.ROOT)
        }
        if (hl != null) s.append("background:").append(hl).append(';')
        r["w:spacing"]?.v?.toFloatOrNull()?.takeIf { it != 0f }?.let { s.append("letter-spacing:").append(n(it / 20f)).append("pt;") }
        r["w:position"]?.v?.toFloatOrNull()?.takeIf { it != 0f }?.let { s.append("position:relative;top:").append(n(-it / 2f)).append("pt;") }
        if (r.on("w:caps")) s.append("text-transform:uppercase;")
        if (r.on("w:smallCaps")) s.append("font-variant:small-caps;")
        if (r["w:em"]?.v.let { it != null && it != "none" }) s.append("text-emphasis:filled dot;text-emphasis-position:under right;-webkit-text-emphasis:filled dot;-webkit-text-emphasis-position:under;")
        border(r["w:bdr"])?.takeIf { it != "0" }?.let { s.append("border:").append(it).append(';') }
        return s.toString()
    }

    // =====================================================================
    // 段落
    // =====================================================================

    /** 当前所在的容器：正文、单元格、文本框、页眉 */
    private class Box(val width: Float, val rels: Map<String, String>, val tableP: Props? = null, val tableR: Props? = null, val sect: Sect, val inCell: Boolean = false, val inPageEdge: Boolean = false)

    private class Out(val html: StringBuilder, var after: Float = 0f, var lastStyle: String? = null, var lastContextual: Boolean = false, var lastBorder: String? = null)

    private class Inline(val props: Props, val box: Box, val leftPx: Float) {
        val sb = StringBuilder()
        var maxSize = 0f
        var lineFactor = 0f
        var cjk = false
        var firstCss: String? = null
        /** 上一个字：中文挨着英文数字时 Word 会空开四分之一个字 */
        var last = ' '
        var air = true
        var visible = false
        /** 段落一开头就有的分页符 */
        var pageBreaks = 0
        /** 复杂域：0 = 不在域里，1 = 指令部分，2 = 结果部分 */
        val fields = ArrayList<Field>()
    }

    private class Field { var code = StringBuilder(); var result = false; var special: String? = null }

    private var defaultTab = 48f
    private var noteNo = 0
    private var footnotes: Map<String, Node> = emptyMap()
    private var endnotes: Map<String, Node> = emptyMap()

    private fun renderBlocks(nodes: List<Node>, box: Box, out: Out) {
        for (k in nodes) when (k.name) {
            "w:p" -> paragraph(k, box, out, nodes)
            "w:tbl" -> table(k, box, out)
            "w:sdt" -> renderBlocks(k.child("w:sdtContent")?.kids ?: emptyList(), box, out)
            "w:customXml", "w:ins", "w:moveTo", "w:smartTag" -> renderBlocks(k.kids, box, out)
            "mc:AlternateContent" -> renderBlocks((k.child("mc:Choice") ?: k.child("mc:Fallback"))?.kids ?: emptyList(), box, out)
        }
    }

    private fun flushSpace(out: Out) {
        if (out.after > 0.1f) out.html.append("<div class=\"sp\" style=\"height:").append(n(out.after)).append("px\"></div>")
        out.after = 0f
        out.lastBorder = null
    }

    private fun paragraph(node: Node, box: Box, out: Out, siblings: List<Node>) {
        val direct = node.child("w:pPr")
        val styleId = direct?.child("w:pStyle")?.v?.takeIf { styles.containsKey(it) } ?: defaultPara
        val st = styled(styleId)
        val pp = baseP.copy().add(box.tableP).add(st?.p)
        val numPr = direct?.child("w:numPr") ?: st?.p?.get("w:numPr")
        val numId = numPr?.child("w:numId")?.v ?: st?.p?.get("w:numPr")?.child("w:numId")?.v
        val num = nums[numId ?: ""]
        var lvl = numPr?.child("w:ilvl")?.v?.toIntOrNull()
        if (num != null && lvl == null) lvl = num.levels.entries.firstOrNull { it.value.child("w:pStyle")?.v == styleId }?.key ?: 0
        val level = if (num != null) num.levels[lvl!!.coerceIn(0, 8)] else null
        if (level != null) {
            pp.add(level.child("w:pPr"))
            // 编号写在样式里时，样式自己的缩进说了算
            if (direct?.child("w:numPr") == null) st?.node?.child("w:pPr")?.child("w:ind")?.let { ind -> pp.add(Node("", emptyMap()).also { it.kids += ind }) }
        }
        pp.add(direct)
        val markR = baseR.copy().add(box.tableR).add(st?.r)

        val mark = markR.copy().add(direct?.child("w:rPr"))
        val ind = pp["w:ind"]
        val em = px(size(markR) * 20f)
        fun side(a: String, b: String, chars: String) = ind?.int(chars)?.takeIf { it != 0f }?.let { it / 100f * em } ?: px(ind?.int(a) ?: ind?.int(b) ?: 0f)
        val left = side("w:left", "w:start", "w:leftChars")
        val right = side("w:right", "w:end", "w:rightChars")
        // 首行缩进按字符数时，以这段文字真正的字号为准
        val firstRunSize = node.kids.firstOrNull { it.name == "w:r" && it.child("w:t") != null }?.child("w:rPr")?.child("w:sz")?.v?.toFloatOrNull()?.div(2f) ?: size(markR)
        val charPx = px(firstRunSize * 20f)
        val first = ind?.int("w:firstLineChars")?.takeIf { it != 0f }?.let { it / 100f * charPx }
            ?: ind?.int("w:hangingChars")?.takeIf { it != 0f }?.let { -it / 100f * charPx }
            ?: ind?.int("w:firstLine")?.let { px(it) } ?: ind?.int("w:hanging")?.let { -px(it) } ?: 0f

        val il = Inline(markR, box, left)
        il.air = pp["w:autoSpaceDE"]?.on != false
        if (level != null && num != null) {
            val l = lvl!!.coerceIn(0, 8)
            val raw = nextNumber(numId!!, num, l)
            val nr = mark.copy().add(level.child("w:rPr"))
            val bullet = level.child("w:numFmt")?.v == "bullet"
            val label = if (bullet) symbols(raw, level.path("w:rPr", "w:rFonts")?.get("w:ascii")).let { if (it == "o") "○" else it } else raw
            if (bullet) nr.m.remove("w:rFonts")
            nr.m.remove("w:u")
            if (label.isNotEmpty()) {
                emit(il, label, nr, countSize = false)
                when (level.child("w:suff")?.v) {
                    "nothing" -> {}
                    "space" -> il.sb.append(' ')
                    else -> il.sb.append("<span class=\"tab\" data-n=\"1\"></span>")
                }
            }
            il.visible = true
        }
        il.last = ' '
        inlines(node.kids, il, null)

        // ---- 行距 ----
        val sz = if (il.maxSize > 0f) il.maxSize else size(mark)
        val mf = fonts(mark)
        val factor = if (il.lineFactor > 0f) il.lineFactor else if (il.maxSize == 0f) max(mf.latin.line, if (mf.east.line > 1.5f) mf.east.line else 1.15f) else mf.latin.line
        val sp = pp["w:spacing"]
        var single = sz * factor
        val grid = box.sect.grid
        if (grid > 0f && pp["w:snapToGrid"]?.on != false && !box.inPageEdge && (!box.inCell || gridInTable)) single = max(1f, ceil(single / grid - 0.02f)) * grid
        val line = sp?.int("w:line")
        val height = when {
            line == null || line <= 0f -> single
            sp["w:lineRule"] == "exact" -> line / 20f
            sp["w:lineRule"] == "atLeast" -> max(line / 20f, single)
            else -> single * line / 240f
        }
        val lineUnit = if (grid > 0f) grid else 12f
        fun gap(a: String, lines: String, auto: String): Float = when {
            sp?.get(auto).let { it == "1" || it == "true" || it == "on" } -> px(280f)
            sp?.int(lines).let { it != null && it != 0f } -> sp!!.int(lines)!! / 100f * lineUnit * 4f / 3f
            else -> px(sp?.int(a) ?: 0f)
        }
        var before = gap("w:before", "w:beforeLines", "w:beforeAutospacing")
        var after = gap("w:after", "w:afterLines", "w:afterAutospacing")
        val contextual = pp.on("w:contextualSpacing")
        if (contextual && out.lastStyle == styleId) before = 0f
        if (out.lastContextual && out.lastStyle == styleId) out.after = 0f

        // ---- 边框底纹：相邻几段边框一样时连成一个框 ----
        val bdr = pp["w:pBdr"]
        val sides = listOf("top", "left", "bottom", "right").associateWith { bdr?.child("w:$it") }.filterValues { border(it).let { b -> b != null && b != "0" } }
        val fill = shade(pp["w:shd"])
        val sig = if (sides.isEmpty() && fill == null) null else sides.entries.joinToString { it.key + border(it.value) } + "|$fill|$left|$right"
        val joined = sig != null && sig == out.lastBorder
        val nextSame = sig != null && siblings.getOrNull(siblings.indexOfFirst { it === node } + 1)?.takeIf { it.name == "w:p" }?.child("w:pPr").let { nx ->
            nx != null && direct != null && xmlSame(nx.child("w:pBdr"), direct.child("w:pBdr")) && nx.child("w:pStyle")?.v == direct.child("w:pStyle")?.v && xmlSame(nx.child("w:ind"), direct.child("w:ind"))
        }

        val css = StringBuilder()
        // 前一段的段后和这一段的段前，Word 默认取大的那个，不相加
        val top = if (sumGaps) out.after + before else max(out.after, before)
        val inner = joined && fill != null
        if (top > 0.05f) css.append(if (inner) "padding-top:" else "margin-top:").append(n(top)).append("px;")
        if (left != 0f) css.append("margin-left:").append(n(left)).append("px;")
        if (right != 0f) css.append("margin-right:").append(n(right)).append("px;")
        if (first != 0f) css.append("text-indent:").append(n(first)).append("px;")
        css.append("line-height:").append(n(height)).append("pt;")
        css.append(il.firstCss?.let { c -> STRUT.findAll(c).joinToString("") { it.value } } ?: "font-family:${mf.css};")
        css.append("font-size:").append(n(sz)).append("pt;")
        when (pp["w:jc"]?.v) {
            "center" -> css.append("text-align:center;")
            "right", "end" -> css.append("text-align:right;")
            "both" -> css.append("text-align:justify;")
            "distribute" -> css.append("text-align:justify;text-align-last:justify;text-justify:inter-character;")
        }
        for ((k, b) in sides) {
            if (k == "top" && joined || k == "bottom" && nextSame) continue
            css.append("border-").append(k).append(':').append(border(b)).append(";padding-").append(k).append(':').append(n((b?.int("w:space") ?: 1f) * 4f / 3f)).append("px;")
        }
        if (fill != null) css.append("background:#").append(fill).append(';')

        val names = ArrayList<String>()
        names += "p"
        if (pp["w:keepNext"]?.on == true && !box.inCell) names += "kn"
        if (pp["w:keepLines"]?.on == true) names += "kl"
        if (pp["w:widowControl"]?.on != false) names += "wc"
        if (sides.isNotEmpty()) names += "bd"
        names += cls(css.toString())

        if (pp["w:pageBreakBefore"]?.on == true && !box.inCell && !box.inPageEdge) out.html.append(PB)
        val tabs = tabStops(pp, st)
        // 只有一个分页符的段落不再占一行
        repeat(il.pageBreaks) { out.html.append(PB) }
        if (il.pageBreaks > 0 && !il.visible) out.after = 0f
        else {
            out.html.append("<div class=\"").append(names.joinToString(" ")).append('"')
            if (left != 0f) out.html.append(" data-l=\"").append(n(left)).append('"')
            if (tabs.isNotEmpty()) out.html.append(" data-t=\"").append(tabs).append('"')
            out.html.append('>')
            if (!il.visible) out.html.append("<br>")
            out.html.append(il.sb)
            out.html.append("</div>")
            out.after = after
        }
        out.lastStyle = styleId
        out.lastContextual = contextual
        out.lastBorder = sig
    }

    private val STRUT = Regex("font-family:[^;]*;")
    private val PB = "<div class=\"pb\"></div>"

    private fun xmlSame(a: Node?, b: Node?): Boolean {
        if (a == null || b == null) return a === b
        return a.name == b.name && a.attrs == b.attrs && a.kids.size == b.kids.size && a.kids.indices.all { xmlSame(a.kids[it], b.kids[it]) }
    }

    private fun tabStops(pp: Props, st: Style?): String {
        val all = java.util.TreeMap<Float, String>()
        for (t in listOfNotNull(st?.p?.get("w:tabs"), pp["w:tabs"])) for (x in t.all("w:tab")) {
            val pos = px(x.int("w:pos") ?: continue)
            when (val v = x.v) {
                "clear" -> all.remove(pos)
                "bar" -> {}
                else -> all[pos] = (when (v) { "right", "end", "decimal" -> "r"; "center" -> "c"; else -> "l" }) + ":" + (when (x["w:leader"]) { "dot", "middleDot" -> "d"; "hyphen", "underscore", "heavy" -> "u"; else -> "" })
            }
        }
        return all.entries.joinToString(",") { n(it.key) + ":" + it.value }
    }

    // ---------------- 行内内容 ----------------

    private fun inlines(kids: List<Node>, il: Inline, link: Props?) {
        for (k in kids) when (k.name) {
            "w:r" -> run(k, il)
            "w:hyperlink", "w:ins", "w:moveTo", "w:smartTag", "w:customXml", "w:dir", "w:bdo" -> inlines(k.kids, il, link)
            "w:sdt" -> inlines(k.child("w:sdtContent")?.kids ?: emptyList(), il, link)
            "w:fldSimple" -> {
                val sp = special(k["w:instr"].orEmpty())
                if (sp != null) {
                    val r = k.child("w:r")?.child("w:rPr")
                    emitField(il, sp, runProps(r, il))
                } else inlines(k.kids, il, link)
            }
            "m:oMath", "m:oMathPara" -> math(k, il)
        }
    }

    private fun math(k: Node, il: Inline) {
        val r = il.props.copy()
        fun walk(x: Node) {
            when (x.name) {
                "m:t" -> emit(il, x.text, r)
                "m:f" -> { x.child("m:num")?.let(::walk); emit(il, "/", r); x.child("m:den")?.let(::walk) }
                "m:sSup", "m:sSub", "m:sSubSup" -> {
                    x.child("m:e")?.let(::walk)
                    for ((tag, va) in listOf("m:sub" to "subscript", "m:sup" to "superscript")) x.child(tag)?.let { s ->
                        val rr = r.copy().also { it.m["w:vertAlign"] = Node("w:vertAlign", mapOf("w:val" to va)) }
                        fun txt(y: Node): String = y.text + y.kids.joinToString("") { txt(it) }
                        emit(il, txt(s), rr)
                    }
                }
                "m:rad" -> { emit(il, "√(", r); x.child("m:e")?.let(::walk); emit(il, ")", r) }
                "m:d" -> { emit(il, "(", r); x.all("m:e").forEach(::walk); emit(il, ")", r) }
                else -> x.kids.forEach(::walk)
            }
        }
        walk(k)
    }

    private fun special(code: String): String? = when (code.trim().split(Regex("\\s+")).firstOrNull()?.uppercase(Locale.ROOT)) {
        "PAGE" -> "pn"
        "NUMPAGES", "SECTIONPAGES" -> "pt"
        else -> null
    }

    private fun runProps(rPr: Node?, il: Inline): Props {
        val r = il.props.copy()
        rPr?.child("w:rStyle")?.v?.let { r.add(styled(it)?.r) }
        return r.add(rPr)
    }

    private fun emitField(il: Inline, kind: String, r: Props) {
        val f = fonts(r)
        val css = runCss(r, f)
        note(il, css, r, f, cjk = false)
        if (kind == "pt") usesTotal = true
        il.sb.append("<span class=\"").append(kind).append(' ').append(cls(css)).append("\">1</span>")
        il.last = if (il.last != ' ' && isHan(il.last) && il.air) { il.sb.insert(il.sb.lastIndexOf("<span"), '\u2005'); '0' } else '0'
    }

    private var usesTotal = false

    private fun note(il: Inline, css: String, r: Props, f: Fonts, cjk: Boolean) {
        il.visible = true
        val s = size(r)
        if (s > il.maxSize) { il.maxSize = s; il.firstCss = css }
        il.lineFactor = max(il.lineFactor, if (cjk) max(f.east.line, f.latin.line) else f.latin.line)
    }

    private fun isHan(c: Char) = c in '\u3400'..'\u9FFF' || c in '\u3040'..'\u30FF'

    private fun spaced(il: Inline, t: String): String {
        if (!il.air) return t
        val sb = StringBuilder(t.length + 8)
        for (c in t) {
            val a = il.last
            if (isHan(a) && c.code < 0x250 && c.isLetterOrDigit() || isHan(c) && a.code < 0x250 && (a.isLetterOrDigit() || a == '%')) sb.append('\u2005')
            sb.append(c)
            il.last = c
        }
        return sb.toString()
    }

    private fun emit(il: Inline, plain: String, r: Props, countSize: Boolean = true) {
        if (plain.isEmpty() || r.on("w:vanish")) return
        val text = spaced(il, plain)
        val f = fonts(r)
        val css = runCss(r, f)
        val cjk = text.any { isCjk(it) || it in SHARED_MARKS }
        if (countSize) note(il, css, r, f, cjk) else il.visible = true
        il.sb.append("<span class=\"").append(cls(css)).append("\">")
        if (text.any { it in SHARED_MARKS } && f.latin.css != f.east.css) {
            // 中文里的引号、省略号、破折号要用中文字体，不然会变成又窄又挤的西文标点
            val chinese = text.any { isCjk(it) } || text.all { it in SHARED_MARKS }
            var i = 0
            while (i < text.length) {
                var j = i
                while (j < text.length && text[j] in SHARED_MARKS) j++
                if (j > i && chinese) il.sb.append("<span style=\"font-family:").append(f.east.css).append("\">").append(text, i, j).append("</span>")
                else if (j > i) il.sb.append(text, i, j)
                i = j
                while (j < text.length && text[j] !in SHARED_MARKS) j++
                il.sb.append(esc(text.substring(i, j)))
                i = j
            }
        } else il.sb.append(esc(text))
        il.sb.append("</span>")
    }

    private fun run(node: Node, il: Inline) {
        val r = runProps(node.child("w:rPr"), il)
        val hidden = il.fields.any { !it.result } || il.fields.any { it.special != null }
        for (k in node.kids) when (k.name) {
            "w:fldChar" -> when (k["w:fldCharType"]) {
                "begin" -> il.fields += Field()
                "separate" -> il.fields.lastOrNull()?.let { f -> f.result = true; f.special = special(f.code.toString()); f.special?.let { emitField(il, it, r) } }
                "end" -> if (il.fields.isNotEmpty()) {
                    val f = il.fields.removeAt(il.fields.size - 1)
                    if (!f.result) special(f.code.toString())?.let { emitField(il, it, r) }
                }
            }
            "w:instrText" -> il.fields.lastOrNull()?.let { if (!it.result) it.code.append(k.text) }
            "w:t" -> if (!hidden) emit(il, k.text, r)
            "w:tab", "w:ptab" -> if (!hidden) {
                il.visible = true
                val f = fonts(r)
                note(il, runCss(r, f), r, f, false)
                val u = r["w:u"]?.v.let { it != null && it != "none" }
                il.sb.append("<span class=\"tab").append(if (u) " tu" else "").append('"')
                if (k.name == "w:ptab") il.sb.append(" data-p=\"").append(k["w:alignment"] ?: "left").append('"')
                il.sb.append("></span>")
            }
            "w:br" -> if (k["w:type"] == "page") {
                if (!il.box.inCell && !il.box.inPageEdge) { if (il.visible) il.sb.append("<span class=\"pbi\"></span><br>") else il.pageBreaks++ }
            } else if (k["w:type"] != "column") { il.sb.append("<br>"); il.visible = true }
            "w:cr" -> { il.sb.append("<br>"); il.visible = true }
            "w:noBreakHyphen" -> emit(il, "\u2011", r)
            "w:softHyphen" -> il.sb.append("&shy;")
            "w:sym" -> k["w:char"]?.toIntOrNull(16)?.let { emit(il, symbols(it.toChar().toString(), k["w:font"]), r) }
            "w:drawing" -> k.kids.forEach { drawing(it, il) }
            "w:pict", "w:object" -> vml(k, il)
            "mc:AlternateContent" -> {
                val c = k.child("mc:Choice") ?: k.child("mc:Fallback")
                c?.kids?.forEach { x -> if (x.name == "w:drawing") x.kids.forEach { drawing(it, il) } else if (x.name == "w:pict") vml(x, il) }
            }
            "w:ruby" -> k.child("w:rubyBase")?.let { b -> inlines(b.kids, il, null) }
            "w:footnoteReference", "w:endnoteReference" -> {
                val src = if (k.name == "w:footnoteReference") footnotes else endnotes
                src[k["w:id"] ?: ""]?.let { nt ->
                    noteNo++
                    val sup = r.copy().also { it.m["w:vertAlign"] = Node("w:vertAlign", mapOf("w:val" to "superscript")) }
                    emit(il, "$noteNo", sup)
                    notes += noteNo to nt
                }
            }
        }
    }

    private val notes = ArrayList<Pair<Int, Node>>()

    // =====================================================================
    // 图片、文本框
    // =====================================================================

    private val extracted = HashMap<String, String>()
    /** 手机没法显示的图（EMF / WMF 等） */
    private var lost = 0

    private fun media(rid: String?, box: Box): String? {
        val path = resolve(box.rels[rid ?: return null] ?: return null)
        extracted[path]?.let { return it }
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "jfif")) { lost++; return null }
        val e = zip.getEntry(path) ?: return null
        val f = File(mediaDir, "img_${extracted.size}.$ext")
        zip.getInputStream(e).use { i -> FileOutputStream(f).use { i.copyTo(it) } }
        return f.toURI().toString().replaceFirst(Regex("^file:/+"), "file:///").also { extracted[path] = it }
    }

    private fun emu(v: String?) = (v?.toFloatOrNull() ?: 0f) / 9525f

    private fun picture(pic: Node, w: Float, h: Float, box: Box): String? {
        val fillN = pic.child("pic:blipFill") ?: pic.find("a:blip")?.let { pic } ?: return null
        val src = media((fillN.child("a:blip") ?: fillN.find("a:blip"))?.get("r:embed"), box) ?: return null
        val rot = (pic.path("pic:spPr", "a:xfrm")?.int("rot") ?: 0f) / 60000f
        val turn = if (rot != 0f) "transform:rotate(${n(rot)}deg);" else ""
        val c = fillN.child("a:srcRect")
        fun cut(a: String) = (c?.int(a) ?: 0f).coerceIn(0f, 90000f) / 100000f
        val l = cut("l"); val t = cut("t"); val rr = cut("r"); val b = cut("b")
        if (l + t + rr + b < 0.001f || l + rr > 0.98f || t + b > 0.98f) return "<img src=\"$src\" style=\"width:${n(w)}px;height:${n(h)}px;$turn\">"
        val iw = w / (1 - l - rr)
        val ih = h / (1 - t - b)
        return "<span class=\"crop\" style=\"width:${n(w)}px;height:${n(h)}px;$turn\"><img src=\"$src\" style=\"position:absolute;left:${n(-l * iw)}px;top:${n(-t * ih)}px;width:${n(iw)}px;height:${n(ih)}px\"></span>"
    }

    private fun drawing(d: Node, il: Inline) {
        val ext = d.child("wp:extent")
        var w = emu(ext?.get("cx"))
        var h = emu(ext?.get("cy"))
        if (d.name != "wp:inline" && d.name != "wp:anchor") return
        if (d["hidden"] == "1") return
        val box = il.box
        val inline = d.name == "wp:inline"
        // 比页面还大的图缩到放得下
        val maxH = box.sect.contentH * 0.97f
        val fit = min(1f, min(if (inline || w > box.sect.pageW) box.width / max(1f, w) else 1f, maxH / max(1f, h)))
        w *= fit; h *= fit
        val data = d.path("a:graphic", "a:graphicData") ?: return
        val body = graphic(data, w, h, box) ?: return
        if (inline) {
            il.sb.append(body)
            il.visible = true
            return
        }
        anchor(d, body, w, h, il)
    }

    private fun graphic(data: Node, w: Float, h: Float, box: Box): String? {
        data.child("pic:pic")?.let { return picture(it, w, h, box) }
        data.child("wps:wsp")?.let { return shape(it, w, h, box) }
        val g = data.child("wpg:wgp") ?: data.child("wpc:wpc") ?: run { lost++; return null }
        return group(g, w, h, box)
    }

    private fun group(g: Node, w: Float, h: Float, box: Box): String {
        val x = g.path("wpg:grpSpPr", "a:xfrm")
        val cw = x?.child("a:chExt")?.let { emu(it["cx"]) }?.takeIf { it > 0f } ?: w
        val ch = x?.child("a:chExt")?.let { emu(it["cy"]) }?.takeIf { it > 0f } ?: h
        val ox = emu(x?.child("a:chOff")?.get("x"))
        val oy = emu(x?.child("a:chOff")?.get("y"))
        val sb = StringBuilder("<span class=\"box\" style=\"display:inline-block;position:relative;width:${n(w)}px;height:${n(h)}px\">")
        for (k in g.kids) {
            if (k.name !in setOf("pic:pic", "wps:wsp", "wpg:grpSp")) continue
            val f = (k.child("pic:spPr") ?: k.child("wps:spPr") ?: k.child("wpg:grpSpPr"))?.child("a:xfrm") ?: continue
            val kw = emu(f.child("a:ext")?.get("cx")) * w / cw
            val kh = emu(f.child("a:ext")?.get("cy")) * h / ch
            val kx = (emu(f.child("a:off")?.get("x")) - ox) * w / cw
            val ky = (emu(f.child("a:off")?.get("y")) - oy) * h / ch
            val inner = when (k.name) { "pic:pic" -> picture(k, kw, kh, box); "wps:wsp" -> shape(k, kw, kh, box); else -> group(k, kw, kh, box) } ?: continue
            sb.append("<span style=\"position:absolute;left:${n(kx)}px;top:${n(ky)}px\">").append(inner).append("</span>")
        }
        return sb.append("</span>").toString()
    }

    private fun shape(s: Node, w: Float, h: Float, box: Box): String? {
        val pr = s.child("wps:spPr")
        val ln = pr?.child("a:ln")
        val color = hex(ln?.path("a:solidFill", "a:srgbClr")?.get("val"))
        val styleLine = (s.path("wps:style", "a:lnRef")?.get("idx")?.toIntOrNull() ?: 0) > 0
        val lined = ln?.child("a:noFill") == null && (ln?.child("a:solidFill") != null || styleLine)
        val lw = (ln?.int("w") ?: 9525f) / 9525f
        val css = StringBuilder("display:inline-block;box-sizing:border-box;vertical-align:bottom;")
        val geom = pr?.child("a:prstGeom")?.get("prst").orEmpty()
        val content = s.path("wps:txbx", "w:txbxContent")
        if (geom.contains("onnector") || geom == "line") {
            if (!lined) return null
            val vertical = h > w
            return "<span style=\"display:inline-block;width:${n(max(w, 1f))}px;height:${n(max(h, 1f))}px;border-${if (vertical) "left" else "top"}:${n(max(0.8f, lw))}px solid #${color ?: "000"}\"></span>"
        }
        if (content == null && geom !in setOf("rect", "roundRect", "ellipse")) return null
        if (lined) css.append("border:${n(max(0.8f, lw))}px solid #${color ?: "000"};")
        hex(pr?.path("a:solidFill", "a:srgbClr")?.get("val"))?.let { css.append("background:#$it;") }
        if (geom == "ellipse") css.append("border-radius:50%;")
        if (geom == "roundRect") css.append("border-radius:${n(min(w, h) * 0.16f)}px;")
        val b = s.child("wps:bodyPr")
        fun inset(a: String, def: Float) = b?.get(a)?.let { emu(it) } ?: def
        val l = inset("lIns", 9.6f); val r = inset("rIns", 9.6f); val t = inset("tIns", 4.8f); val bt = inset("bIns", 4.8f)
        return textBox(content?.kids ?: emptyList(), w, h, css.append("padding:${n(t)}px ${n(r)}px ${n(bt)}px ${n(l)}px;").toString(), w - l - r, b?.get("anchor") == "ctr", box)
    }

    private fun textBox(kids: List<Node>, w: Float, h: Float, css: String, innerW: Float, middle: Boolean, box: Box): String {
        val o = Out(StringBuilder())
        renderBlocks(kids, Box(max(20f, innerW), box.rels, sect = box.sect, inCell = true, inPageEdge = box.inPageEdge), o)
        val flex = if (middle) "display:inline-flex;flex-direction:column;justify-content:center;" else ""
        return "<div class=\"box\" style=\"$css${flex}width:${n(w)}px;min-height:${n(h)}px\">${o.html}</div>"
    }

    /** 浮动的图和文本框：衬于文字上下的按坐标摆，四周环绕的左右浮动，上下型的独占一行 */
    private fun anchor(d: Node, body: String, w: Float, h: Float, il: Inline) {
        val s = il.box.sect
        val ph = d.child("wp:positionH")
        val pv = d.child("wp:positionV")
        val fromPage = ph?.get("relativeFrom") == "page"
        val area = if (fromPage) s.pageW else il.box.width
        val x0 = when (ph?.child("wp:align")?.let { textOf(it) }) {
            "center" -> (area - w) / 2f
            "right", "outside" -> area - w
            "left", "inside" -> 0f
            else -> emu(ph?.child("wp:posOffset")?.let { textOf(it) })
        } - if (fromPage) s.left else 0f
        val fromTop = pv?.get("relativeFrom").let { it == "page" || it == "margin" || it == "topMargin" }
        val vAlign = pv?.child("wp:align")?.let { textOf(it) }
        val y = if (vAlign != null) when (vAlign) { "center" -> (s.contentH - h) / 2f; "bottom" -> s.contentH - h; else -> 0f }
        else emu(pv?.child("wp:posOffset")?.let { textOf(it) }) - if (pv?.get("relativeFrom") == "page") s.top else 0f
        val wrap = d.kids.firstOrNull { it.name.startsWith("wp:wrap") }?.name
        val x = x0 - il.leftPx
        when {
            wrap == "wp:wrapTopAndBottom" && !il.box.inPageEdge ->
                il.sb.append("<span class=\"solid\" style=\"display:block;text-indent:0;padding:${n(if (fromTop) 0f else max(0f, y))}px 0 4px ${n(max(0f, x))}px\">").append(body).append("</span>")
            (wrap == "wp:wrapSquare" || wrap == "wp:wrapTight" || wrap == "wp:wrapThrough") && w < il.box.width * 0.75f && !il.box.inPageEdge -> {
                val rightSide = x0 + w / 2f > il.box.width / 2f
                il.sb.insert(0, "<span class=\"solid\" style=\"float:${if (rightSide) "right" else "left"};text-indent:0;margin:${n(if (fromTop) 0f else max(0f, y))}px ${if (rightSide) "0 4px 12px" else "12px 4px ${n(max(0f, x))}px"}\">$body</span>")
            }
            else -> {
                val z = if (d["behindDoc"] == "1") "z-index:-1;" else "z-index:2;"
                // 没有自己位置的段落里也要有一个落脚点
                il.sb.insert(0, "<span class=\"fl${if (fromTop && !il.box.inPageEdge) " ap" else ""}\" data-y=\"${n(y)}\" style=\"left:${n(x)}px;top:${n(if (fromTop) 0f else y)}px;text-indent:0;$z\">$body</span>")
            }
        }
    }

    private fun textOf(k: Node) = k.text.trim()

    private fun vml(p: Node, il: Inline) {
        fun visit(s: Node) {
            if (s.name !in setOf("v:shape", "v:rect", "v:roundrect", "v:oval", "v:group")) { s.kids.forEach { visit(it) }; return }
            val st = (s["style"] ?: "").split(';').mapNotNull { it.split(':', limit = 2).takeIf { a -> a.size == 2 }?.let { a -> a[0].trim() to a[1].trim() } }.toMap()
            fun len(k: String): Float {
                val v = st[k] ?: return 0f
                val f = Regex("-?[0-9.]+").find(v)?.value?.toFloatOrNull() ?: return 0f
                return when { v.endsWith("in") -> f * 96f; v.endsWith("cm") -> f * 37.8f; v.endsWith("mm") -> f * 3.78f; v.endsWith("px") -> f; else -> f * 4f / 3f }
            }
            if (s.child("v:textpath") != null) return // 水印字
            var w = len("width"); var h = len("height")
            if (w <= 0f || h <= 0f) { if (s.name == "v:group") s.kids.forEach { visit(it) }; return }
            val fit = min(1f, min(il.box.width / w, il.box.sect.contentH * 0.97f / h)); w *= fit; h *= fit
            val txt = s.find("w:txbxContent")
            val img = s.child("v:imagedata")
            val body = when {
                img != null -> media(img["r:id"], il.box)?.let { "<img src=\"$it\" style=\"width:${n(w)}px;height:${n(h)}px\">" }
                txt != null -> textBox(txt.kids, w, h, "display:inline-block;box-sizing:border-box;padding:5px 10px;" + (if (s["stroked"] == "f") "" else "border:1px solid #000;") + (hex(s["fillcolor"]?.removePrefix("#"))?.let { "background:#$it;" } ?: ""), w - 20f, false, il.box)
                else -> null
            } ?: return
            il.visible = true
            if (st["position"] == "absolute") il.sb.insert(0, "<span class=\"fl\" style=\"left:${n(len("margin-left") - il.leftPx)}px;top:${n(len("margin-top"))}px;text-indent:0;z-index:${if ((st["z-index"] ?: "1").startsWith("-")) -1 else 2}\">$body</span>")
            else il.sb.append(body)
        }
        p.kids.forEach { visit(it) }
    }

    // =====================================================================
    // 表格
    // =====================================================================

    private class Cell(val node: Node, val col: Int, val span: Int) { var rows = 1; var skip = false; val pr = node.child("w:tcPr") }

    private fun rowsOf(t: Node): List<Node> = t.kids.flatMap {
        when (it.name) { "w:tr" -> listOf(it); "w:sdt" -> rowsOf(it.child("w:sdtContent") ?: it); "w:ins", "w:customXml" -> rowsOf(it); else -> emptyList() }
    }

    private fun cellsOf(r: Node): List<Node> = r.kids.flatMap {
        when (it.name) { "w:tc" -> listOf(it); "w:sdt" -> cellsOf(it.child("w:sdtContent") ?: it); "w:customXml" -> cellsOf(it); else -> emptyList() }
    }

    private fun table(t: Node, box: Box, out: Out) {
        val pr = t.child("w:tblPr")
        val chain = tableChain(pr?.child("w:tblStyle")?.v ?: defaultTable)
        val tp = Props()
        val margins = HashMap<String, Float>()
        val tb = HashMap<String, Node>()
        for (n in chain.mapNotNull { it.child("w:tblPr") } + listOfNotNull(pr)) {
            tp.add(n)
            n.child("w:tblCellMar")?.kids?.forEach { m -> margins[m.name.drop(2).replace("start", "left").replace("end", "right")] = px(m.int("w:w") ?: 0f) }
            n.child("w:tblBorders")?.kids?.forEach { b -> tb[b.name.drop(2).replace("start", "left").replace("end", "right")] = b }
        }
        val styleP = Props(); val styleR = Props()
        for (n in chain) { styleP.add(n.child("w:pPr")); styleR.add(n.child("w:rPr")) }
        val cond = HashMap<String, List<Node>>()
        for (n in chain) for (c in n.all("w:tblStylePr")) c["w:type"]?.let { cond[it] = (cond[it] ?: emptyList()) + c }

        // ---- 网格 ----
        val rows = rowsOf(t)
        if (rows.isEmpty()) return
        var grid = t.child("w:tblGrid")?.all("w:gridCol")?.map { px(it.int("w:w") ?: 0f) } ?: emptyList()
        val cells = rows.map { r ->
            var c = r.path("w:trPr", "w:gridBefore")?.v?.toIntOrNull() ?: 0
            cellsOf(r).map { tc ->
                val span = tc.path("w:tcPr", "w:gridSpan")?.v?.toIntOrNull()?.coerceIn(1, 200) ?: 1
                Cell(tc, c, span).also { c += span }
            }
        }
        val cols = cells.maxOf { r -> r.lastOrNull()?.let { it.col + it.span } ?: 0 }
        if (cols == 0) return
        // Word 的自动表格以单元格写明的宽度为准，网格里的数常常是旧的
        fun tcw(c: Cell): Float? = c.pr?.child("w:tcW")?.takeIf { it["w:type"] == "dxa" || it["w:type"] == null }?.int("w:w")?.takeIf { it > 0f }?.let { px(it) }
        val votes = Array(cols) { HashMap<Float, Int>() }
        for (r in cells) for (c in r) if (c.span == 1) tcw(c)?.let { votes[c.col][it] = (votes[c.col][it] ?: 0) + 1 }
        // 同一列各行写得不一样时，听多数的
        val told = Array(cols) { i -> votes[i].entries.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key }
        val fallback = box.width / cols
        var widths = FloatArray(cols) { i -> told[i] ?: grid.getOrNull(i)?.takeIf { it > 0f } ?: if (grid.isEmpty()) fallback else 1f }
        if (tp["w:tblLayout"]?.get("w:type") == "fixed" && grid.size >= cols && grid.sum() > 1f) widths = FloatArray(cols) { grid[it] }
        grid = widths.toList()
        val tw = tp["w:tblW"]
        val room = box.width
        val want = when (tw?.get("w:type")) {
            "pct" -> (tw["w:w"]?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100f) else v.toFloatOrNull()?.div(5000f) } ?: 1f).coerceIn(0.05f, 1.5f) * room
            "dxa" -> tw.int("w:w")?.takeIf { it > 0f }?.let { px(it) }?.takeIf { told.all { x -> x == null } } ?: grid.sum()
            else -> grid.sum()
        }
        val padL = margins["left"] ?: 7.2f
        val padR = margins["right"] ?: 7.2f
        val limit = if (box.inCell) room else min(room + padL + padR, box.sect.pageW - 16f)
        val width = min(want, limit).coerceAtLeast(12f)
        val k = width / max(1f, grid.sum())
        widths = FloatArray(cols) { grid[it] * k }

        // ---- 竖向合并 ----
        for (r in cells.indices) for (c in cells[r]) {
            val vm = c.pr?.child("w:vMerge") ?: continue
            if (vm.v != "restart" && r > 0 && cells[r - 1].any { it.col == c.col && it.pr?.child("w:vMerge") != null }) { c.skip = true; continue }
            var e = r + 1
            while (e < cells.size && cells[e].any { it.col == c.col && it.pr?.child("w:vMerge").let { m -> m != null && m.v != "restart" } }) e++
            c.rows = e - r
        }

        flushSpace(out)
        val left = px(tp["w:tblInd"]?.int("w:w") ?: 0f) - if (compat < 15 && !box.inCell) padL else 0f
        val place = when (tp["w:jc"]?.v) { "center" -> "margin-left:${n((room - width) / 2f)}px;"; "right", "end" -> "margin-left:${n(room - width)}px;"; else -> if (left != 0f) "margin-left:${n(left)}px;" else "" }
        out.html.append("<table style=\"width:").append(n(width)).append("px;").append(place).append("\"><colgroup>")
        widths.forEach { out.html.append("<col style=\"width:").append(n(it)).append("px\">") }
        out.html.append("</colgroup>")

        val look = tp["w:tblLook"]
        val bits = look?.v?.toIntOrNull(16) ?: 0
        fun flag(a: String, bit: Int, inv: Boolean = false): Boolean {
            val on = look?.get(a)?.let { it == "1" || it == "true" } ?: (bits and bit != 0)
            return on != inv
        }
        val firstRow = flag("w:firstRow", 0x20); val lastRow = flag("w:lastRow", 0x40)
        val firstCol = flag("w:firstColumn", 0x80); val lastCol = flag("w:lastColumn", 0x100)
        val hBand = flag("w:noHBand", 0x200, inv = true)
        val bandSize = tp["w:tblStyleRowBandSize"]?.v?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        var headOpen = true

        rows.forEachIndexed { ri, r ->
            val trPr = r.child("w:trPr")
            val head = headOpen && trPr?.child("w:tblHeader")?.on == true
            if (!head) headOpen = false
            val hgt = trPr?.child("w:trHeight")
            out.html.append("<tr class=\"").append(if (head) "hd" else "").append(if (trPr?.child("w:cantSplit")?.on == true) " cs" else "").append('"')
            hgt?.int("w:val")?.let { out.html.append(" style=\"height:").append(n(px(it))).append("px\"") }
            out.html.append('>')
            fun blank(span: Int) { if (span > 0) out.html.append("<td colspan=\"$span\"></td>") }
            blank(cells[ri].firstOrNull()?.col ?: 0)
            for (c in cells[ri]) {
                if (c.skip) continue
                val lastR = ri + c.rows == rows.size
                val lastC = c.col + c.span >= cols
                val conds = ArrayList<Node>()
                fun use(k0: String) { cond[k0]?.let { conds += it } }
                if (hBand && !(firstRow && ri == 0)) use(if (((ri - if (firstRow) 1 else 0) / bandSize) % 2 == 0) "band1Horz" else "band2Horz")
                if (firstCol && c.col == 0) use("firstCol")
                if (lastCol && lastC) use("lastCol")
                if (firstRow && ri == 0) use("firstRow")
                if (lastRow && lastR && rows.size > 1) use("lastRow")

                val st = StringBuilder()
                fun edge(side: String, outer: Boolean, insideKey: String) {
                    var b: Node? = if (outer) tb[side] else tb[insideKey]
                    for (cd in conds) cd.path("w:tcPr", "w:tcBorders")?.let { x -> (x.child("w:$side") ?: if (outer) null else x.child("w:$insideKey"))?.let { b = it } }
                    c.pr?.child("w:tcBorders")?.let { x -> (x.child("w:$side") ?: when (side) { "left" -> x.child("w:start"); "right" -> x.child("w:end"); else -> null })?.let { b = it } }
                    border(b)?.takeIf { it != "0" }?.let { st.append("border-").append(side).append(':').append(it).append(';') }
                }
                edge("top", ri == 0, "insideH"); edge("bottom", lastR, "insideH")
                edge("left", c.col == 0, "insideV"); edge("right", lastC, "insideV")
                var bg: String? = null
                for (x in chain.map { it.child("w:tcPr") } + conds.map { it.child("w:tcPr") } + c.pr) x?.child("w:shd")?.let { s -> bg = shade(s) }
                bg?.let { st.append("background:#").append(it).append(';') }
                val own = c.pr?.child("w:tcMar")
                fun pad(s: String, alt: String, d: Float) = own?.let { it.child("w:$s") ?: it.child("w:$alt") }?.int("w:w")?.let { px(it) } ?: margins[s] ?: d
                val pt = pad("top", "top", 0f); val pb = pad("bottom", "bottom", 0f)
                val pl = pad("left", "start", 7.2f); val prr = pad("right", "end", 7.2f)
                st.append("padding:${n(pt)}px ${n(prr)}px ${n(pb)}px ${n(pl)}px;")
                st.append("vertical-align:").append(when (c.pr?.child("w:vAlign")?.v) { "center" -> "middle"; "bottom" -> "bottom"; else -> "top" }).append(';')
                val vertical = c.pr?.child("w:textDirection")?.v.let { it != null && it.startsWith("tb") || it == "btLr" }
                out.html.append("<td class=\"").append(cls(st.toString())).append('"')
                if (c.span > 1) out.html.append(" colspan=\"").append(c.span).append('"')
                if (c.rows > 1) out.html.append(" rowspan=\"").append(c.rows).append('"')
                out.html.append('>')
                var cw = 0f
                for (i in c.col until min(cols, c.col + c.span)) cw += widths[i]
                val cp = styleP.copy(); val cr = styleR.copy()
                conds.forEach { cp.add(it.child("w:pPr")); cr.add(it.child("w:rPr")) }
                val o = Out(out.html)
                if (vertical) out.html.append("<div style=\"writing-mode:vertical-rl;margin:0 auto\">")
                renderBlocks(c.node.kids, Box(max(8f, cw - pl - prr), box.rels, cp, cr, box.sect, inCell = true, inPageEdge = box.inPageEdge), o)
                flushSpace(o)
                if (vertical) out.html.append("</div>")
                out.html.append("</td>")
            }
            blank(cols - (cells[ri].lastOrNull()?.let { it.col + it.span } ?: 0))
            out.html.append("</tr>")
        }
        out.html.append("</table>")
        out.lastStyle = null
        out.lastContextual = false
    }

    // =====================================================================
    // 分节、页眉页脚
    // =====================================================================

    private class Sect(val node: Node?) {
        private val sz = node?.child("w:pgSz")
        private val mar = node?.child("w:pgMar")
        private fun tw(a: String, d: Float) = (mar?.int(a) ?: d) / 15f
        val pageW = ((sz?.int("w:w") ?: 11906f) / 15f).coerceIn(150f, 3200f)
        val pageH = ((sz?.int("w:h") ?: 16838f) / 15f).coerceIn(150f, 3200f)
        val left = (tw("w:left", 1800f) + tw("w:gutter", 0f)).coerceIn(0f, pageW * 0.4f)
        val right = tw("w:right", 1800f).coerceIn(0f, pageW * 0.4f)
        val top = kotlin.math.abs(tw("w:top", 1440f)).coerceIn(0f, pageH * 0.4f)
        val bottom = kotlin.math.abs(tw("w:bottom", 1440f)).coerceIn(0f, pageH * 0.4f)
        val header = tw("w:header", 851f).coerceIn(0f, pageH * 0.3f)
        val footer = tw("w:footer", 992f).coerceIn(0f, pageH * 0.3f)
        val contentW get() = pageW - left - right
        val contentH get() = pageH - top - bottom
        /** 文档网格的行距（磅），0 = 不对齐网格 */
        val grid = node?.child("w:docGrid")?.takeIf { it["w:type"] == "lines" || it["w:type"] == "linesAndChars" || it["w:type"] == "snapToChars" }?.int("w:linePitch")?.div(20f) ?: 0f
        val titlePg = node?.child("w:titlePg")?.on ?: false
        fun samePage(o: Sect) = pageW == o.pageW && pageH == o.pageH && left == o.left && right == o.right && top == o.top && bottom == o.bottom
    }

    private var compat = 12
    private var sumGaps = false
    private var gridInTable = false

    private fun run(): List<PageHtml> {
        val doc = part("word/document.xml") ?: throw IOException("不是有效的 Word（.docx）文件")
        val body = doc.child("w:body") ?: throw IOException("Word 文件里没有内容")
        loadTheme(); loadStyles(); loadNumbering()
        val settings = part("word/settings.xml")
        settings?.child("w:defaultTabStop")?.int("w:val")?.takeIf { it > 0f }?.let { defaultTab = px(it) }
        settings?.child("w:compat")?.all("w:compatSetting")?.firstOrNull { it["w:name"] == "compatibilityMode" }?.v?.toIntOrNull()?.let { compat = it }
        settings?.child("w:compat")?.let { c ->
            sumGaps = c.child("w:doNotUseHTMLParagraphAutoSpacing")?.on ?: false
            gridInTable = c.child("w:adjustLineHeightInTable")?.on ?: false
        }
        val evenOdd = settings?.child("w:evenAndOddHeaders")?.on ?: false
        footnotes = part("word/footnotes.xml")?.all("w:footnote")?.filter { it["w:type"] == null }?.associateBy { it["w:id"] ?: "" } ?: emptyMap()
        endnotes = part("word/endnotes.xml")?.all("w:endnote")?.filter { it["w:type"] == null }?.associateBy { it["w:id"] ?: "" } ?: emptyMap()
        val docRels = rels("word/document.xml")

        // 按分节符切开；连续分节而且纸张一样的并在一起
        class Part(var sect: Sect, val kids: ArrayList<Node>)
        val parts = ArrayList<Part>()
        var cur = ArrayList<Node>()
        fun close(s: Node?) {
            val sect = Sect(s)
            val prev = parts.lastOrNull()
            if (prev != null && s?.child("w:type")?.v == "continuous" && prev.sect.samePage(sect)) prev.kids.addAll(cur) else parts += Part(sect, cur)
            cur = ArrayList()
        }
        for (k in body.kids) {
            if (k.name == "w:sectPr") { close(k); continue }
            cur.add(k)
            k.path("w:pPr", "w:sectPr")?.let { close(it) }
        }
        if (cur.isNotEmpty() || parts.isEmpty()) close(null)

        val refs = HashMap<String, String>()
        return parts.mapIndexed { i, pt ->
            val s = pt.sect
            s.node?.kids?.forEach { r -> if (r.name == "w:headerReference" || r.name == "w:footerReference") r["r:id"]?.let { refs[(if (r.name == "w:headerReference") "h" else "f") + "_" + (r["w:type"] ?: "default")] = it } }
            val o = Out(StringBuilder())
            renderBlocks(pt.kids, Box(s.contentW, docRels, sect = s), o)
            flushSpace(o)
            if (notes.isNotEmpty()) {
                o.html.append("<div style=\"width:33%;border-top:1px solid #000;margin:14px 0 6px\"></div>")
                for ((no, nt) in notes.toList()) {
                    val first = nt.kids.firstOrNull { it.name == "w:p" }
                    o.html.append("<div style=\"float:left;font-size:9pt;line-height:12pt;width:18px\">").append(no).append("</div>")
                    if (first != null) renderBlocks(nt.kids, Box(s.contentW - 18f, docRels, sect = s), o)
                }
                notes.clear()
            }
            val edges = LinkedHashMap<String, String>()
            for ((key, id) in refs) {
                val kind = key.substringAfter('_')
                if (kind == "even" && !evenOdd || kind == "first" && !s.titlePg) continue
                val path = resolve(docRels[id] ?: continue)
                val e = Out(StringBuilder())
                part(path)?.let { renderBlocks(it.kids, Box(s.contentW, rels(path), sect = s, inPageEdge = true), e) }
                edges[key] = e.html.toString()
            }
            val pg = s.node?.child("w:pgNumType")
            PageHtml(
                body = o.html.toString(),
                css = CSS + classes.entries.joinToString("\n") { ".${it.value}{${it.key}}" },
                width = s.pageW, height = s.pageH,
                margins = PageHtml.Margins(s.top, s.right, s.bottom, s.left), headerAt = s.header, footerAt = s.footer,
                edges = edges, titlePage = s.titlePg, evenOdd = evenOdd,
                startNo = pg?.get("w:start")?.toIntOrNull(), numFmt = pg?.get("w:fmt"),
                usesTotal = usesTotal, tab = defaultTab, lostPictures = if (i == parts.size - 1) lost else 0,
            )
        }
    }
}
