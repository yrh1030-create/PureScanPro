package com.purescan.pro

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.purescan.pro.ui.AppNavHost
import com.purescan.pro.ui.Routes
import com.purescan.pro.utils.DocumentEdgeDetector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 真的打开每个二级页面、点上面的按钮，不只是画出来看看 */
abstract class RealScreensBase {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    protected lateinit var dir: File
    protected lateinit var nav: NavHostController

    protected fun wait(what: String, ok: () -> Boolean) = rule.waitUntil(what, 60_000) { ok() }
    protected fun shows(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    protected fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1200)
        rule.waitForIdle()
        val b = rule.runOnUiThread {
            val v = rule.activity.window.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        File(dir, "ui_real_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun open(route: String, name: String, loaded: () -> Boolean = { true }) {
        rule.runOnUiThread { nav.navigate(route) }
        wait(name, loaded)
        shot(name)
        rule.runOnUiThread { nav.popBackStack() }
        rule.waitForIdle()
    }

    protected val repo get() = ApplicationProvider.getApplicationContext<PureScanApp>().container.repository
    protected var id = 0L
    protected fun ready() = runBlocking { repo.isDocumentReady(id) }
    protected fun pages() = runBlocking { repo.getPages(id) }

    protected fun start(photo: String = "41_spread.jpg", crop: Boolean = false) {
        val d = System.getProperty("scan.samples")?.let { File(it) }
        assumeTrue(d != null && d.isDirectory)
        dir = d!!
        nu.pattern.OpenCV.loadLocally()
        DocumentEdgeDetector.markLoaded()
        id = runBlocking {
            repo.createDocument("练习册").also { id ->
                val raw = repo.store.newPageFile("raw").also { out ->
                    val b = android.graphics.BitmapFactory.decodeFile(File(dir, photo).path).copy(Bitmap.Config.ARGB_8888, true)
                    if (crop) {
                        // 往纸上写几笔蓝的、画个红勾
                        val p = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 7f; isAntiAlias = true; color = android.graphics.Color.rgb(45, 65, 150) }
                        val c = android.graphics.Canvas(b)
                        for (k in 0..5) c.drawArc(600f + k * 90, 1120f, 680f + k * 90, 1230f, 20f, 290f, false, p)
                        p.color = android.graphics.Color.rgb(200, 45, 40)
                        c.drawLine(900f, 1500f, 960f, 1570f, p); c.drawLine(960f, 1570f, 1090f, 1420f, p)
                    }
                    out.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 93, it) }
                }
                repo.addRawPage(id, raw, null, autoCrop = crop, quad = if (crop) null else com.purescan.pro.utils.Quad.FULL)
                while (!repo.isDocumentReady(id)) kotlinx.coroutines.delay(100)
            }
        }
        rule.setContent { Chinese { nav = rememberNavController(); AppNavHost(nav) } }
        rule.waitForIdle()
    }

    protected fun go(route: String) = rule.runOnUiThread { nav.navigate(route) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class RealButtonsTest : RealScreensBase() {
    @Test
    fun buttonsWork() {
        start()
        go(Routes.detail(id))
        wait("文档页") { shows("点开可重拍") }
        rule.onNodeWithText("更多").performClick()
        wait("菜单") { shows("删除整份文档") }
        // 不点“改名字”：Robolectric 对弹窗里的输入框会一直重新测量，停不下来
        rule.onNodeWithText("换分类").performClick()
        wait("分类") { shows("放到哪个分类") }
        rule.onNodeWithText("取消").performClick()
        wait("关掉了") { !shows("放到哪个分类") && !shows("删除整份文档") }
        rule.onNodeWithText("1").performClick()
        wait("大图") { shows("分成两页") }
        rule.onNodeWithText("分成两页").performClick()
        wait("分开了") { pages().size == 2 && ready() && shows("合回一页") }
        rule.onNodeWithText("合回一页").performClick()
        wait("合回去了") { pages().size == 1 && ready() && shows("分成两页") }
        rule.runOnUiThread { nav.popBackStack() }
        wait("回到首页") { shows("发微信") }
        rule.onNodeWithText("更多").performClick()
        wait("更多页") { shows("自动存网盘") }
        rule.onNodeWithText("自动存网盘").performClick()
        wait("网盘页") { shows("登录夸克网盘") }
        rule.onNodeWithText("其他网盘和更多设置").performClick()
        wait("展开") { shows("WebDAV") && shows("收起") }
        assertEquals(1, pages().size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class RealScreensTest : RealScreensBase() {
    @Test
    fun secondLevelScreensOpen() {
        start("01_flat_tilt.jpg", crop = true)
        val page = pages()[0].id
        open(Routes.done(id), "done")
        open(Routes.CLOUD, "cloud")
        open(Routes.SETTINGS, "settings")
        open(Routes.crop(page), "crop") { shows("好了") }
        open(Routes.handwriting(page), "handwriting") { !shows("正在擦掉") }
        open(Routes.ocr(id), "ocr")
        open(Routes.merge("INVOICE2"), "merge")
    }
}
