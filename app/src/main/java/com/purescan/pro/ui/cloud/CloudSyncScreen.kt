@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.cloud

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.purescan.pro.appContainer
import com.purescan.pro.cloud.CloudSync
import com.purescan.pro.cloud.QuarkProvider
import com.purescan.pro.cloud.WebDavProvider
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.toast
import com.purescan.pro.utils.PdfQuality
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 云同步设置：扫描存本地，连上 WiFi 自动上传到夸克网盘 / WebDAV */
@Composable
fun CloudSyncScreen(nav: NavController) {
    val ctx = LocalContext.current
    val cs = ctx.appContainer.cloudSettings
    val s by cs.state.collectAsStateWithLifecycle()
    val running by remember { CloudSync.observeRunning(ctx) }.collectAsState(initial = false)
    val scope = rememberCoroutineScope()

    var testing by remember { mutableStateOf<String?>(null) }
    var cookieDialog by remember { mutableStateOf(false) }
    var dav by remember { mutableStateOf(Triple(s.webdavUrl, s.webdavUser, s.webdavPass)) }
    var davFolder by remember { mutableStateOf(s.webdavFolder) }
    var quarkFolder by remember { mutableStateOf(s.quarkFolder) }

    fun change(t: (com.purescan.pro.cloud.CloudSettings.State) -> com.purescan.pro.cloud.CloudSettings.State) {
        cs.update(t)
        CloudSync.schedule(ctx, 10)
    }

    fun saveDav() = change {
        it.copy(webdavUrl = dav.first.trim(), webdavUser = dav.second.trim(), webdavPass = dav.third, webdavFolder = davFolder.trim())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("云同步") }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "扫描后先保存在手机本地；开启后，每份文档会自动导出为 PDF，在连上 WiFi 时后台上传到 “根文件夹/分类/文档名.pdf”，修改后会自动更新云端文件。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
            )
            SwitchRow("自动云同步", "总开关", s.enabled) { v -> change { it.copy(enabled = v) } }
            SwitchRow("仅 WiFi 上传", "关闭后使用流量也会上传", s.wifiOnly) { v -> change { it.copy(wifiOnly = v) } }
            SwitchRow("按分类建子文件夹", "如 全能纯净扫/合同/xxx.pdf", s.groupByCategory) { v -> change { it.copy(groupByCategory = v) } }
            Text("上传 PDF 清晰度", style = MaterialTheme.typography.labelLarge)
            PdfQuality.entries.forEach { q ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = s.quality == q, onClick = { change { it.copy(quality = q) } }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = s.quality == q, onClick = { change { it.copy(quality = q) } })
                    Text(q.label)
                }
            }

            // ---------------- 夸克网盘 ----------------
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("夸克网盘", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Switch(checked = s.quarkEnabled, onCheckedChange = { v -> change { it.copy(quarkEnabled = v) } })
                    }
                    Text(
                        "⚠ 夸克未开放官方上传接口，这里使用夸克网页版接口，夸克升级后可能失效；登录信息只保存在本机。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        if (QuarkProvider.looksLoggedIn(s.quarkCookie)) "状态：已登录 ${s.quarkNick}" else "状态：未登录",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { nav.navigate(Routes.QUARK_LOGIN) }) { Text("网页登录夸克") }
                        OutlinedButton(onClick = { cookieDialog = true }) { Text("粘贴 Cookie") }
                    }
                    OutlinedTextField(
                        value = quarkFolder, onValueChange = { quarkFolder = it }, singleLine = true,
                        label = { Text("夸克网盘中的根文件夹") }, modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = testing == null && s.quarkCookie.isNotBlank(),
                            onClick = {
                                change { it.copy(quarkFolder = quarkFolder.trim()) }
                                testing = "quark"
                                scope.launch {
                                    try {
                                        val r = QuarkProvider(cs.state.value.quarkCookie) { nc -> cs.update { it.copy(quarkCookie = nc) } }.test()
                                        cs.update { it.copy(quarkNick = r.removePrefix("已登录：")) }
                                        ctx.toast("夸克：$r")
                                    } catch (e: Exception) {
                                        ctx.toast("夸克连接失败：${e.message}")
                                    } finally {
                                        testing = null
                                    }
                                }
                            }
                        ) { Text(if (testing == "quark") "测试中…" else "保存并测试") }
                        TextButton(
                            enabled = s.quarkCookie.isNotBlank(),
                            onClick = {
                                CookieManager.getInstance().removeAllCookies(null)
                                change { it.copy(quarkCookie = "", quarkNick = "", quarkEnabled = false) }
                                scope.launch { ctx.appContainer.repository.cloudSyncDao.resetProvider("quark") }
                            }
                        ) { Text("退出登录") }
                    }
                }
            }

            // ---------------- WebDAV ----------------
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("WebDAV", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Switch(checked = s.webdavEnabled, onCheckedChange = { v -> saveDav(); change { it.copy(webdavEnabled = v) } })
                    }
                    Text(
                        "坚果云：https://dav.jianguoyun.com/dav/（密码用“第三方应用密码”）\n群晖 / NAS / Nextcloud：填 WebDAV 地址\nAlist：http://IP:5244/dav/（可把夸克网盘挂载到 Alist 后用这种方式上传，最稳定）",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
                    )
                    OutlinedTextField(
                        value = dav.first, onValueChange = { dav = dav.copy(first = it) }, singleLine = true,
                        label = { Text("服务器地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dav.second, onValueChange = { dav = dav.copy(second = it) }, singleLine = true,
                        label = { Text("账号") }, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dav.third, onValueChange = { dav = dav.copy(third = it) }, singleLine = true,
                        label = { Text("密码 / 应用密码") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = davFolder, onValueChange = { davFolder = it }, singleLine = true,
                        label = { Text("根文件夹") }, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        enabled = testing == null && dav.first.isNotBlank(),
                        onClick = {
                            saveDav()
                            testing = "webdav"
                            scope.launch {
                                try {
                                    val r = WebDavProvider(dav.first, dav.second, dav.third).test()
                                    ctx.toast("WebDAV：$r")
                                } catch (e: Exception) {
                                    ctx.toast("WebDAV 连接失败：${e.message}")
                                } finally {
                                    testing = null
                                }
                            }
                        }
                    ) { Text(if (testing == "webdav") "测试中…" else "保存并测试") }
                }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (running) "正在上传…" else "同步状态", style = MaterialTheme.typography.titleSmall)
                    if (s.lastRunAt > 0) {
                        Text(
                            SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(s.lastRunAt)) + "  " + s.lastMessage,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
                        )
                    }
                    if (!s.anyReady) {
                        Text("请打开总开关，并至少配置好一个云端", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Button(
                    enabled = s.anyReady && !running,
                    onClick = {
                        saveDav()
                        CloudSync.schedule(ctx, 0)
                        ctx.toast(if (s.wifiOnly) "已加入上传队列（连接 WiFi 时开始）" else "已开始同步")
                    }
                ) { Text("立即同步") }
            }
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(24.dp))
        }
    }

    if (cookieDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cookieDialog = false },
            title = { Text("粘贴夸克 Cookie") },
            text = {
                Column {
                    Text(
                        "电脑浏览器登录 pan.quark.cn → F12 → 网络 → 任意请求的 Cookie 请求头，整段复制粘贴到这里。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = text, onValueChange = { text = it }, minLines = 3, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val c = text.trim().removePrefix("Cookie:").trim()
                    if (QuarkProvider.looksLoggedIn(c)) {
                        change { it.copy(quarkCookie = c, quarkEnabled = true) }
                        ctx.toast("已保存，请点“保存并测试”确认")
                        cookieDialog = false
                    } else ctx.toast("Cookie 中没有找到登录信息（__pus / __puus）")
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { cookieDialog = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/** 在 App 内登录夸克网页版，登录成功后自动读取 Cookie */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun QuarkLoginScreen(nav: NavController) {
    val ctx = LocalContext.current
    val cs = ctx.appContainer.cloudSettings
    var desktop by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var detected by remember { mutableStateOf(false) }

    fun readCookie(): String {
        val cm = CookieManager.getInstance()
        val parts = listOfNotNull(cm.getCookie("https://pan.quark.cn"), cm.getCookie("https://drive.quark.cn"))
        val map = LinkedHashMap<String, String>()
        parts.flatMap { it.split(";") }.map { it.trim() }.filter { it.contains('=') }
            .forEach { map[it.substringBefore('=')] = it.substringAfter('=') }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun finish() {
        val c = readCookie()
        if (QuarkProvider.looksLoggedIn(c)) {
            CookieManager.getInstance().flush()
            cs.update { it.copy(quarkCookie = c, quarkEnabled = true) }
            CloudSync.schedule(ctx, 10)
            ctx.toast("夸克登录成功，已开启夸克上传")
            nav.popBackStack()
        } else {
            ctx.toast("还没有检测到登录，请先完成登录")
        }
    }

    val webView = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    loading = true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    loading = false
                    detected = QuarkProvider.looksLoggedIn(readCookie())
                }
            }
            loadUrl("https://pan.quark.cn/")
        }
    }
    DisposableEffect(Unit) { onDispose { webView.destroy() } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("登录夸克网盘") },
                actions = {
                    TextButton(onClick = {
                        desktop = !desktop
                        webView.settings.userAgentString = if (desktop) DESKTOP_UA else null
                        webView.reload()
                    }) { Text(if (desktop) "手机版" else "电脑版") }
                    Button(onClick = { finish() }, modifier = Modifier.padding(end = 8.dp)) { Text(if (detected) "完成 ✓" else "完成") }
                }
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text(
                if (detected) "已检测到登录，点右上角“完成”" else "请在下方页面登录夸克（手机号验证码登录；页面打不开登录框时切换“电脑版”）",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            AndroidView(factory = { webView }, modifier = Modifier.weight(1f).fillMaxWidth())
        }
    }
}
