package com.purescan.pro.ui.done

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.appContainer
import com.purescan.pro.data.DocumentEntity
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.TextInputDialog
import com.purescan.pro.ui.components.toast
import com.purescan.pro.ui.share.SendTo
import com.purescan.pro.ui.share.rememberShareActions
import com.purescan.pro.ui.theme.WeChatGreen
import com.purescan.pro.utils.AutoTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DoneViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository
    val docId: Long = state.get<Long>("docId") ?: -1L
    val document = repo.observeDocument(docId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pages = repo.observePages(docId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList<PageEntity>())
    val organizing = repo.organizing
    fun rename(t: String) = viewModelScope.launch { repo.rename(docId, t) }
}

/** 扫完就到这一页：后台自动处理，点一下绿色按钮直接发微信 */
@Composable
fun DoneScreen(nav: NavController, vm: DoneViewModel = viewModel()) {
    val ctx = LocalContext.current
    val doc by vm.document.collectAsStateWithLifecycle()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val organizing by vm.organizing.collectAsStateWithLifecycle()
    val share = rememberShareActions()

    val done = pages.count { !it.isProcessing && !it.pendingInit }
    val processed = pages.isNotEmpty() && done == pages.size
    // 首页文字识别完才有正式文件名；识别不出来也最多等 6 秒，不会卡住
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(processed) {
        if (processed) {
            delay(6000)
            waited = true
        }
    }
    val named = doc?.let { !AutoTitle.isPlaceholder(it.title) } == true || pages.firstOrNull()?.ocrJson != null
    val ready = processed && (named || waited)

    // 还没处理完就点了按钮：记下来，处理完自动继续
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(ready, pending) {
        val p = pending
        if (ready && p != null) {
            pending = null
            p()
        }
    }
    fun run(action: () -> Unit) {
        if (ready) action() else pending = action
    }

    var rename by remember { mutableStateOf(false) }
    val storagePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) run { share.saveToAlbum(vm.docId) } else ctx.toast("需要存储权限才能存到相册")
    }
    fun home() = nav.popBackStack(Routes.HOME, inclusive = false)
    BackHandler { home() }

    DoneContent(
        doc = doc,
        pages = pages,
        done = done,
        processed = processed,
        naming = !named && vm.docId in organizing,
        waiting = pending != null,
        onRename = { rename = true },
        onWeChat = { run { share.pdf(listOf(vm.docId), SendTo.WECHAT) } },
        onOther = { run { share.pdf(listOf(vm.docId), SendTo.OTHER) } },
        onWord = { run { share.word(vm.docId, SendTo.OTHER) } },
        onExcel = { run { share.excel(vm.docId, SendTo.OTHER) } },
        onAlbum = {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else run { share.saveToAlbum(vm.docId) }
        },
        onOpen = { nav.navigate(Routes.detail(vm.docId)) },
        onAgain = { nav.navigate(Routes.camera()) { popUpTo(Routes.HOME) } },
        onHome = { home() },
    )
    if (rename) {
        TextInputDialog("改个名字", doc?.title ?: "", onConfirm = { vm.rename(it); rename = false }, onDismiss = { rename = false })
    }
}

@Composable
fun DoneContent(
    doc: DocumentEntity?,
    pages: List<PageEntity>,
    done: Int,
    processed: Boolean,
    naming: Boolean,
    waiting: Boolean,
    onRename: () -> Unit,
    onWeChat: () -> Unit,
    onOther: () -> Unit,
    onWord: () -> Unit,
    onExcel: () -> Unit,
    onAlbum: () -> Unit,
    onOpen: () -> Unit,
    onAgain: () -> Unit,
    onHome: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (processed) Icon(Icons.Default.CheckCircle, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            else CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                if (processed) "扫好了，共 ${pages.size} 页" else "正在自动处理 $done/${pages.size}",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
            )
        }
        if (!processed) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { if (pages.isEmpty()) 0f else done.toFloat() / pages.size },
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onRename)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (naming) "正在识别标题…" else doc?.title ?: "",
                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Default.Edit, "改名", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
        }
        Spacer(Modifier.height(12.dp))
        LazyRow(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                Box(
                    Modifier
                        .size(190.dp, 268.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(onClick = onOpen),
                    contentAlignment = Alignment.Center
                ) {
                    PageImage(p.imagePath, p.rotationDegrees, Modifier.fillMaxSize(), sizePx = 700)
                    if (p.isProcessing) CircularProgressIndicator()
                    Surface(color = Color.Black.copy(alpha = 0.5f), shape = RoundedCornerShape(topStart = 8.dp), modifier = Modifier.align(Alignment.BottomEnd)) {
                        Text("${i + 1}", color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                }
            }
        }
        TextButton(onClick = onOpen) { Text("点开看大图，不满意可以单页重拍") }
        Button(
            onClick = onWeChat,
            enabled = pages.isNotEmpty() && !waiting,
            colors = ButtonDefaults.buttonColors(containerColor = WeChatGreen, contentColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
        ) {
            Text(if (waiting) "处理完马上发送…" else "发送到微信", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth()) {
            SmallAction(Icons.Default.IosShare, "其他分享", onOther, Modifier.weight(1f))
            SmallAction(Icons.Default.Description, "转 Word", onWord, Modifier.weight(1f))
            SmallAction(Icons.Default.TableChart, "转 Excel", onExcel, Modifier.weight(1f))
            SmallAction(Icons.Default.PhotoLibrary, "存相册", onAlbum, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onHome, modifier = Modifier.weight(1f)) { Text("回首页") }
            OutlinedButton(onClick = onAgain, modifier = Modifier.weight(1f)) { Text("继续扫下一份") }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SmallAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
