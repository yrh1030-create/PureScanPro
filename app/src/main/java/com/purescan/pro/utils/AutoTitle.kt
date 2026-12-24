package com.purescan.pro.utils

import com.purescan.pro.utils.OcrAndOfficeExportUtils.OcrLine
import kotlin.math.abs
import kotlin.math.max

/**
 * 根据首页文字自动起文档名，例如“会议纪要(第19期)”“XX工程施工合同”。
 * 判断依据：字号比正文大、位置靠上且居中、以公文/单据名称结尾、不像一句正文。
 */
object AutoTitle {

    private val SUFFIX = Regex(
        "(合同|协议|协议书|纪要|会议记录|通知|通知书|通报|公告|公示|报告|请示|批复|函|决定|意见|方案|预案|计划|总结|制度|办法|规定|细则|" +
            "证明|证书|委托书|承诺书|授权书|责任书|说明|说明书|清单|明细|明细表|汇总表|申请表|登记表|审批表|验收表|签到表|考勤表|表|" +
            "申请|申请书|签证单|联系单|通知单|报销单|送货单|入库单|出库单|结算单|收据|收条|借条|欠条|发票|凭证|日志|简历|试卷|目录|标书)$"
    )
    private val ISSUE = Regex("第?[0-9０-９〇零一二三四五六七八九十百]+[期号次]")
    private val ISSUE_FULL = Regex("第[0-9０-９〇零一二三四五六七八九十百]+[期次]")
    private val DATE_LIKE = Regex("^[0-9０-９〇零一二三四五六七八九十年月日./\\-:：\\s]+$")
    private val SENTENCE = Regex("[，。；！？,;]")

    /** 系统自动生成的临时名（用户改过的名字不会匹配，因此不会被覆盖） */
    private val PLACEHOLDER = Regex("^(扫描文档|相册导入|提取文字|去手写) \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}$")

    fun isPlaceholder(title: String) = PLACEHOLDER.matches(title)

    private fun clean(s: String) = s.replace(Regex("\\s+"), "")
        .trim('《', '》', '“', '”', '"', '\'', '.', '·', '-', '—', '_', '*', '|', '、')

    /** 全是汉字的行，平均每个字多宽 */
    private fun pitch(l: OcrLine): Float? {
        val t = clean(l.text)
        return if (t.length >= 3 && t.all { it.code in 0x4E00..0x9FFF }) (l.right - l.left) / t.length.toFloat() else null
    }

    private fun letters(s: String) = s.count { it.isLetter() }

    /** 识别不出像标题的文字时返回 null */
    fun suggest(all: List<OcrLine>): String? {
        val lines = all.filterNot { it.stamp }
        if (lines.isEmpty()) return null
        val pageBottom = lines.maxOf { it.bottom }
        val pageLeft = lines.minOf { it.left }
        val pageRight = lines.maxOf { it.right }
        val pageCenter = (pageLeft + pageRight) / 2f
        val pageWidth = max(1, pageRight - pageLeft).toFloat()
        val heights = lines.map { it.height }.sorted()
        val median = heights[heights.size / 2].toFloat()
        val top = lines.filter { it.top <= pageBottom * 0.5f }.sortedBy { it.top }

        fun score(l: OcrLine): Float {
            val t = clean(l.text)
            if (letters(t) < 2 || t.length > 40 || DATE_LIKE.matches(t)) return -10f
            var s = (l.height / median).coerceAtMost(4f)
            if (SUFFIX.containsMatchIn(t)) s += 1.6f
            if (abs((l.left + l.right) / 2f - pageCenter) < pageWidth * 0.08f) s += 0.4f
            s += 0.4f * (1f - l.top / (pageBottom * 0.5f))
            if (SENTENCE.containsMatchIn(t)) s -= 2f
            if (t.contains('：') || t.contains(':')) s -= 1.2f
            if (ISSUE.matches(t)) s -= 3f
            return s
        }

        val best = top.maxByOrNull { score(it) } ?: return null
        if (score(best) < 2.2f) return null

        // 标题折成两三行时合并：字号接近、上下相邻、都不像正文
        val parts = ArrayList<OcrLine>()
        parts += best
        val i = top.indexOf(best)
        fun joins(a: OcrLine, b: OcrLine): Boolean {
            val t = clean(b.text)
            // 字号看行高，或者看平均每个字多宽（长短两行量出来的行高会差一些，字宽更稳）
            val pa = pitch(a)
            val pb = pitch(b)
            val sameSize = abs(a.height - b.height) < max(a.height, b.height) * 0.2f ||
                pa != null && pb != null && abs(pa - pb) < max(pa, pb) * 0.12f
            return sameSize && b.height > median * 1.1f &&
                (if (b.top > a.top) b.top - a.bottom else a.top - b.bottom) < max(a.height, b.height) * 1.1f &&
                letters(t) >= 2 && !SENTENCE.containsMatchIn(t) && !t.contains('：') && !ISSUE.matches(t) && !DATE_LIKE.matches(t)
        }
        var k = i - 1
        while (k >= 0 && parts.size < 3 && joins(parts.first(), top[k])) {
            parts.add(0, top[k])
            k--
        }
        k = i + 1
        while (k < top.size && parts.size < 3 && !SUFFIX.containsMatchIn(clean(parts.last().text)) && joins(parts.last(), top[k])) {
            parts += top[k]
            k++
        }
        var title = parts.joinToString("") { clean(it.text) }

        // 期号：会议纪要 + 第19期
        if (!ISSUE_FULL.containsMatchIn(title)) {
            top.firstNotNullOfOrNull { l -> ISSUE_FULL.find(clean(l.text))?.value?.takeIf { clean(l.text).length <= it.length + 6 } }
                ?.let { title += "($it)" }
        }
        title = BitmapUtils.sanitizeFileName(title, "").take(50)
        return title.takeIf { letters(it) >= 2 }
    }
}
