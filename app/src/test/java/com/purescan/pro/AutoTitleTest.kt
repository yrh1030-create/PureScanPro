package com.purescan.pro

import com.purescan.pro.utils.AutoTitle
import com.purescan.pro.utils.OcrAndOfficeExportUtils.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTitleTest {
    private fun line(t: String, cx: Int, top: Int, h: Int) = OcrLine(t, cx - t.length * h / 2, top, cx + t.length * h / 2, top + h, 0)
    private fun body(from: Int) = (0 until 14).map { line("为进一步加强工程质量和安全管理，明确各方责任，经讨论", 620, from + it * 56, 32) }

    @Test fun minutesWithIssue() = assertEquals(
        "会议纪要(第19期)",
        AutoTitle.suggest(listOf(line("会议纪要", 620, 120, 92), line("第 19 期", 620, 250, 34), line("2026年12月10日", 1000, 330, 30)) + body(450))
    )

    @Test fun twoLineContract() = assertEquals(
        "某某街道某某村道路处置工程施工合同",
        AutoTitle.suggest(listOf(line("某某街道某某村道路处置工程", 620, 140, 50), line("施工合同", 620, 215, 50), line("发包人：某某街道办事处", 400, 330, 32)) + body(400))
    )

    @Test fun formTitle() = assertEquals(
        "工程签证单",
        AutoTitle.suggest(listOf(line("工程签证单", 620, 120, 56), line("工程名称", 200, 250, 34), line("施工单位", 700, 250, 34)) + body(400))
    )

    @Test fun plainBodyHasNoTitle() = assertNull(AutoTitle.suggest(body(100)))

    @Test fun onlyPlaceholderNamesAreReplaced() {
        assertTrue(AutoTitle.isPlaceholder("扫描文档 2026-12-23 09:37"))
        assertFalse(AutoTitle.isPlaceholder("扫描文档 张三的合同"))
        assertFalse(AutoTitle.isPlaceholder("会议纪要"))
    }
}
