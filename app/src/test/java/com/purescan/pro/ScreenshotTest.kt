package com.purescan.pro

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.purescan.pro.cloud.CloudSettings
import com.purescan.pro.data.AppDatabase
import com.purescan.pro.data.CategoryEntity
import com.purescan.pro.data.DocumentEntity
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.data.PageEntity
import com.purescan.pro.data.SortMode
import com.purescan.pro.ui.done.DoneContent
import com.purescan.pro.ui.home.DocActions
import com.purescan.pro.ui.home.DocsTab
import com.purescan.pro.ui.home.HomeTab
import com.purescan.pro.ui.home.MainBottomBar
import com.purescan.pro.ui.home.MoreTab
import com.purescan.pro.ui.home.Tools
import com.purescan.pro.ui.theme.PureScanTheme
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.purescan.pro.ui.components.MenuBody
import com.purescan.pro.ui.detail.*
import com.purescan.pro.ui.home.DocMenu
import com.purescan.pro.ui.settings.SettingsContent
import com.purescan.pro.utils.FilterType
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 电脑上没有中文字体回退，指定一个 */
@Composable
internal fun Chinese(content: @Composable () -> Unit) = PureScanTheme {
    val f = File("C:/Windows/Fonts/msyh.ttc")
    val fam = if (f.exists()) FontFamily(Font(f)) else FontFamily.Default
    fun TextStyle.c() = copy(fontFamily = fam)
    val t = Typography()
    MaterialTheme(MaterialTheme.colorScheme, MaterialTheme.shapes, Typography(
        headlineSmall = t.headlineSmall.c(), titleLarge = t.titleLarge.c(), titleMedium = t.titleMedium.c(), titleSmall = t.titleSmall.c(),
        bodyLarge = t.bodyLarge.c(), bodyMedium = t.bodyMedium.c(), bodySmall = t.bodySmall.c(),
        labelLarge = t.labelLarge.c(), labelMedium = t.labelMedium.c(), labelSmall = t.labelSmall.c()), content)
}

/** 在电脑上渲染主要界面，存成图片供查看 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val dir get() = System.getProperty("scan.samples")?.let { File(it) }

    private val now = 1798000000000L
    private fun doc(i: Long, t: String, c: String, pages: Int, img: String, busy: Int = 0, cloud: Boolean = false) = DocumentWithInfo(
        DocumentEntity(i, t, c, false, "", now - i * 86400000, now - i * 86400000), pages, File(dir, img).path, 0, if (cloud) Long.MAX_VALUE else null, busy)
    private val docs get() = listOf(
        doc(1, "某某街道某某村道路硬化及排水处置工程施工合同", "合同", 5, "02_book_stack_new.png", cloud = true),
        doc(2, "会议纪要(第19期)", "会议纪要", 8, "01_flat_tilt_new.png", busy = 3),
        doc(3, "扫描文档 2026-12-21 08:49", "", 4, "04_fold_new.png"),
        doc(4, "工程签证单", "工程资料", 6, "07_curl_table_new.png", cloud = true))
    private val actions = DocActions({}, {}, {}, {})
    private val tools = Tools({}, {}, {}, {}, {}, {})

    private fun shot(name: String, content: @Composable () -> Unit) {
        assumeTrue(dir != null)
        rule.setContent { Chinese(content) }
        rule.waitForIdle()
        Thread.sleep(1500) // 等缩略图加载
        rule.waitForIdle()
        val b = rule.runOnUiThread {
            val v = rule.activity.window.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        File(dir, "ui_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun Frame(tab: Int, content: @Composable (Modifier) -> Unit) = Scaffold(bottomBar = { MainBottomBar(tab, {}, {}) }) { p ->
        Box(Modifier.fillMaxSize()) { content(Modifier.padding(bottom = p.calculateBottomPadding())) }
    }

    @Test fun home() = shot("home") { Frame(0) { HomeTab(docs, setOf(3), emptySet(), CloudSettings.State(), tools, actions, {}, {}, {}, {}, it) } }

    @Test fun all() = shot("docs") {
        Frame(1) { m ->
            DocsTab(docs, AppDatabase.BUILT_IN_CATEGORIES.map { CategoryEntity(it, true) }, null, "", SortMode.UPDATED, false, setOf(3), setOf(2), false,
                actions, {}, {}, {}, {}, {}, {}, {}, m)
        }
    }

    @Test fun more() = shot("more") { Frame(2) { MoreTab(tools, CloudSettings.State(), {}, {}, it) } }

    @Composable
    private fun Page(title: String, bar: @Composable () -> Unit = {}, content: @Composable (Modifier) -> Unit) = Scaffold(
        topBar = {
            @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
            androidx.compose.material3.TopAppBar(title = { androidx.compose.material3.Text(title, maxLines = 1) },
                navigationIcon = { androidx.compose.material3.IconButton({}) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, null) } })
        }, bottomBar = bar
    ) { p -> content(Modifier.padding(p)) }

    @Test fun detail() = shot("detail") {
        Page("某某村道路硬化工程施工合同", { DetailBar({}, {}, {}, {}, {}) }) { ReorderablePageGrid(pages(0), false, emptySet(), { _, _ -> }, {}, it) }
    }

    @Test fun pageView() = shot("page") {
        Page("第 1 页，共 3 页") { PageView(pages(0), 0, {}, PageActions({}, {}, {}, {}, {}, {}, {}, {}), it) }
    }

    @Test fun moreMenu() = shot("menu_more") { MenuBody("更多") { MoreMenu(3, MoreActions({}, {}, {}, {}, {}, {}, {}, {}, {})) } }
    @Test fun convertMenu() = shot("menu_convert") { MenuBody("转成什么") { ConvertMenu(ConvertActions({}, {}, {}, {}, {}, {})) } }
    @Test fun lookMenu() = shot("menu_look") { MenuBody("换效果（整份一起改）") { LookMenu(FilterType.RED_STAMP, false, {}, {}) } }
    @Test fun docMenu() = shot("menu_doc") { MenuBody(docs[0].doc.title) { DocMenu(docs[0], {}, {}, {}, {}, {}, {}, {}, {}) } }
    @Test fun settings() = shot("settings") {
        Page("设置") { SettingsContent(FilterType.RED_STAMP, ImportStyle.COLOR_SCAN, false, {}, {}, {}, it) }
    }

    private fun pages(busy: Int) = listOf("02_book_stack_new.png", "06_wave_new.png", "09_finger_new.png").mapIndexed { i, n ->
        val p = File(dir, n).path
        PageEntity(i + 1L, 1, p, p, null, i, isProcessing = i >= 3 - busy, ocrJson = "[]")
    }

    @Test fun done() = shot("done") {
        DoneContent(docs[0].doc, pages(0), 3, true, false, false, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun doneBusy() = shot("done_busy") {
        DoneContent(docs[2].doc, pages(2), 1, false, true, true, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun camera() = shot("camera") {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.DarkGray)) {
            com.purescan.pro.ui.camera.FreshCard(pages(0)[0], 3, true, {}, {}, Modifier.align(androidx.compose.ui.Alignment.BottomStart).padding(16.dp))
        }
    }

    @Test fun review() = shot("review") { com.purescan.pro.ui.camera.PageReview(pages(0), 2, {}, {}, {}, {}, {}) }
}
