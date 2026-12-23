package com.purescan.pro.ui.home

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.appContainer
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.scanner.rememberDocumentScanLauncher
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.ChoiceDialog
import com.purescan.pro.ui.components.ConfirmDialog
import com.purescan.pro.ui.components.TextInputDialog
import com.purescan.pro.ui.components.findActivity
import com.purescan.pro.ui.components.toast
import com.purescan.pro.ui.merge.MergeMode
import com.purescan.pro.ui.share.SendTo
import com.purescan.pro.ui.share.rememberShareActions
import com.purescan.pro.ui.theme.WeChatGreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val IMPORT_MIME_TYPES = arrayOf(
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/zip", "application/x-zip-compressed", "application/octet-stream", "image/*",
)

private enum class Pick(val label: String) { CAMERA("拍一张"), GALLERY("从相册选一张") }

@Composable
fun MainScreen(nav: NavController, vm: HomeViewModel = viewModel()) {
    val ctx = LocalContext.current
    val recent by vm.recent.collectAsStateWithLifecycle()
    val docs by vm.documents.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val grid by vm.settings.gridView.collectAsStateWithLifecycle()
    val sort by vm.settings.sortMode.collectAsStateWithLifecycle()
    val organizing by vm.organizing.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val cloud by ctx.appContainer.cloudSettings.state.collectAsStateWithLifecycle()
    val incoming by ctx.appContainer.pendingImports.collectAsStateWithLifecycle()
    val share = rememberShareActions()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var focusSearch by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var renameTarget by remember { mutableStateOf<DocumentWithInfo?>(null) }
    var categoryTarget by remember { mutableStateOf<DocumentWithInfo?>(null) }
    var deleteIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var mergeAsk by remember { mutableStateOf(false) }
    var receiptDialog by remember { mutableStateOf(false) }
    var cardDialog by remember { mutableStateOf(false) }
    var manageCategories by remember { mutableStateOf(false) }
    var newCategory by remember { mutableStateOf(false) }
    /** 单张工具：去手写 / 提取文字，记在 saveable 里，拍完照回来还知道要做什么 */
    var singleTool by rememberSaveable { mutableStateOf<String?>(null) }
    var pickSource by remember { mutableStateOf(false) }

    val finished: (Long) -> Unit = { id -> nav.navigate(Routes.done(id)) }

    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }
    // 微信、文件管理器里“用本应用打开”：直接开始转，不再弹选项
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) {
            val uris = incoming
            ctx.appContainer.pendingImports.value = emptyList()
            vm.importFiles(uris, finished)
        }
    }
    // 绿色页头上状态栏用白字
    val view = LocalView.current
    DisposableEffect(tab) {
        val ctl = view.context.findActivity()?.let { a: Activity -> WindowCompat.getInsetsController(a.window, view) }
        val before = ctl?.isAppearanceLightStatusBars
        if (tab == 0) ctl?.isAppearanceLightStatusBars = false
        onDispose { if (before != null) ctl.isAppearanceLightStatusBars = before }
    }

    val scan = rememberDocumentScanLauncher(
        onResult = { uris -> vm.createFromScan(uris, finished) },
        onFallback = { nav.navigate(Routes.camera()) }
    )
    val images = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) vm.importGallery(uris, finished)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importFiles(uris, finished)
    }

    fun openTool(docId: Long, pageId: Long) {
        val t = singleTool
        singleTool = null
        nav.navigate(if (t == TOOL_HANDWRITING) Routes.handwriting(pageId) else Routes.ocr(docId))
    }
    val oneImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val t = singleTool
        if (uri != null && t != null) vm.openSingle(t, uri, ::openTool) else singleTool = null
    }
    val entry = remember(nav) { nav.currentBackStackEntry }
    val shot: StateFlow<String?> = remember(entry) {
        entry?.savedStateHandle?.getStateFlow<String?>(Routes.CAMERA_RESULT, null) ?: MutableStateFlow(null)
    }
    val shotPath by shot.collectAsStateWithLifecycle()
    LaunchedEffect(shotPath) {
        val p = shotPath ?: return@LaunchedEffect
        entry?.savedStateHandle?.set(Routes.CAMERA_RESULT, null)
        singleTool?.let { vm.openSingle(it, p, ::openTool) }
    }

    val tools = Tools(
        scan = { scan(0) },
        images = { images.launch("image/*") },
        files = { files.launch(IMPORT_MIME_TYPES) },
        receipts = { receiptDialog = true },
        card = { cardDialog = true },
        handwriting = { singleTool = TOOL_HANDWRITING; pickSource = true },
        text = { singleTool = TOOL_TEXT; pickSource = true },
    )
    val actions = DocActions(
        open = { nav.navigate(Routes.detail(it.doc.id)) },
        toggle = { d -> selected = if (d.doc.id in selected) selected - d.doc.id else selected + d.doc.id },
        wechat = { share.pdf(listOf(it.doc.id), SendTo.WECHAT) },
        word = { share.word(it.doc.id, SendTo.OTHER) },
        shareOther = { share.pdf(listOf(it.doc.id), SendTo.OTHER) },
        rename = { renameTarget = it },
        category = { categoryTarget = it },
        pin = { vm.togglePin(it) },
        delete = { deleteIds = setOf(it.doc.id) },
    )
    fun switchTo(i: Int) {
        tab = i
        selected = emptySet()
    }
    BackHandler(enabled = selected.isNotEmpty() || tab != 0) {
        if (selected.isNotEmpty()) selected = emptySet() else switchTo(0)
    }

    Scaffold(
        bottomBar = {
            if (selected.isNotEmpty()) SelectionBar(
                count = selected.size,
                onWeChat = { share.pdf(selected.toList(), SendTo.WECHAT); selected = emptySet() },
                onShare = { share.pdf(selected.toList(), SendTo.OTHER); selected = emptySet() },
                onMerge = { mergeAsk = true },
                onDelete = { deleteIds = selected },
                onCancel = { selected = emptySet() },
            ) else MainBottomBar(tab, ::switchTo) { scan(0) }
        }
    ) { padding ->
        // 顶部由各页自己处理，这样绿色页头能铺到状态栏后面
        val m = Modifier.padding(bottom = padding.calculateBottomPadding())
        when (tab) {
            0 -> HomeTab(
                recent, organizing, selected, cloud, tools, actions,
                onSearch = { switchTo(1); focusSearch = true },
                onAllDocs = { switchTo(1) }, onAllTools = { switchTo(2) },
                onCloud = { nav.navigate(Routes.CLOUD) }, modifier = m
            )
            1 -> DocsTab(
                docs, categories, category, query, sort, grid, organizing, selected, focusSearch, actions,
                onQuery = { vm.query.value = it }, onCategory = { vm.category.value = it },
                onManageCategories = { manageCategories = true }, onSort = { vm.setSort(it) },
                onToggleGrid = { vm.toggleGrid() }, onFocused = { focusSearch = false }, modifier = m
            )
            2 -> ToolsTab(tools, m)
            else -> MineTab(cloud, { nav.navigate(Routes.CLOUD) }, { nav.navigate(Routes.SETTINGS) }, m)
        }
    }

    // ---------------- 对话框 ----------------
    renameTarget?.let { d ->
        TextInputDialog("改名", d.doc.title, onConfirm = { vm.rename(d.doc.id, it); renameTarget = null }, onDismiss = { renameTarget = null })
    }
    categoryTarget?.let { d ->
        ChoiceDialog(
            title = "放到哪个分类", options = listOf("") + categories.map { it.name }, selected = d.doc.category,
            label = { it.ifEmpty { "未分类" } },
            onPick = { vm.setCategory(d.doc.id, it); categoryTarget = null }, onDismiss = { categoryTarget = null }
        )
    }
    if (deleteIds.isNotEmpty()) {
        val one = (docs + recent).firstOrNull { it.doc.id == deleteIds.first() }?.takeIf { deleteIds.size == 1 }
        ConfirmDialog(
            "删除文档", if (one != null) "删除「${one.doc.title}」（${one.pageCount} 页）？删了就找不回来了。" else "删除选中的 ${deleteIds.size} 份文档？删了就找不回来了。",
            "删除", onConfirm = { vm.deleteAll(deleteIds); selected = emptySet(); deleteIds = emptySet() }, onDismiss = { deleteIds = emptySet() }
        )
    }
    if (mergeAsk) {
        val list = (docs + recent).distinctBy { it.doc.id }.filter { it.doc.id in selected }
        ConfirmDialog(
            "合并成一份", "把选中的 ${list.size} 份按扫描先后拼成一份，合并后不能再拆开。", "合并",
            onConfirm = { mergeAsk = false; selected = emptySet(); vm.mergeAll(list) { nav.navigate(Routes.detail(it)) } },
            onDismiss = { mergeAsk = false }
        )
    }
    if (receiptDialog) {
        ChoiceDialog("一张 A4 放几张票据", listOf(MergeMode.INVOICE2, MergeMode.INVOICE4), null, { "${it.slots} 张" },
            onPick = { receiptDialog = false; nav.navigate(Routes.merge(it.name)) }, onDismiss = { receiptDialog = false })
    }
    if (cardDialog) {
        ChoiceDialog("扫什么证件", listOf(MergeMode.ID_CARD, MergeMode.DRIVER, MergeMode.PASSPORT, MergeMode.CERT), null,
            { if (it == MergeMode.CERT) "其他证书（A4 大小）" else it.card!!.label },
            onPick = { cardDialog = false; nav.navigate(Routes.merge(it.name)) }, onDismiss = { cardDialog = false })
    }
    if (pickSource) {
        ChoiceDialog(singleTool ?: "", Pick.entries, null, { it.label },
            onPick = {
                pickSource = false
                if (it == Pick.CAMERA) nav.navigate(Routes.camera(single = true)) else oneImage.launch("image/*")
            },
            onDismiss = { pickSource = false; singleTool = null })
    }
    if (manageCategories) {
        val custom = categories.filter { !it.isBuiltIn }.map { it.name }
        ChoiceDialog("管理分类", listOf("＋ 新建分类") + custom.map { "删除「$it」" }, null, { it },
            onPick = { p ->
                manageCategories = false
                if (p.startsWith("＋")) newCategory = true else custom.firstOrNull { "删除「$it」" == p }?.let { vm.deleteCategory(it) }
            },
            onDismiss = { manageCategories = false })
    }
    if (newCategory) {
        TextInputDialog("新建分类", "", label = "如：监理日志", onConfirm = { if (it.isNotBlank()) vm.addCategory(it); newCategory = false }, onDismiss = { newCategory = false })
    }
    busy?.let { BusyDialog(it) }
}

private const val TOOL_HANDWRITING = "去手写"
private const val TOOL_TEXT = "提取文字"

/** 底部栏：中间是大相机按钮 */
@Composable
fun MainBottomBar(tab: Int, onTab: (Int) -> Unit, onScan: () -> Unit) {
    Box(contentAlignment = Alignment.TopCenter) {
        Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(62.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BarItem(Icons.Default.Home, "首页", tab == 0, Modifier.weight(1f)) { onTab(0) }
                BarItem(Icons.Default.Description, "全部文档", tab == 1, Modifier.weight(1f)) { onTab(1) }
                Spacer(Modifier.weight(1.1f))
                BarItem(Icons.Default.Handyman, "工具箱", tab == 2, Modifier.weight(1f)) { onTab(2) }
                BarItem(Icons.Default.Person, "我的", tab == 3, Modifier.weight(1f)) { onTab(3) }
            }
        }
        Box(
            Modifier
                .offset(y = (-14).dp)
                .size(70.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .border(4.dp, MaterialTheme.colorScheme.surface, CircleShape)
                .clickable(onClick = onScan),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.CameraAlt, "开始扫描", Modifier.size(32.dp), tint = Color.White) }
    }
}

@Composable
private fun BarItem(icon: ImageVector, label: String, on: Boolean, modifier: Modifier, tint: Color? = null, onClick: () -> Unit) {
    val c = tint ?: if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Column(
        modifier
            .height(62.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, null, tint = c)
        Text(label, color = c, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SelectionBar(count: Int, onWeChat: () -> Unit, onShare: () -> Unit, onMerge: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
    Surface(shadowElevation = 8.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(62.dp)
        ) {
            BarItem(Icons.Default.Close, "已选 $count", false, Modifier.weight(1f), onClick = onCancel)
            BarItem(Icons.Default.Send, "发微信", true, Modifier.weight(1f), WeChatGreen, onWeChat)
            BarItem(Icons.Default.IosShare, "其他分享", true, Modifier.weight(1f), onClick = onShare)
            if (count > 1) BarItem(Icons.Default.MergeType, "合并", true, Modifier.weight(1f), onClick = onMerge)
            BarItem(Icons.Default.Delete, "删除", true, Modifier.weight(1f), MaterialTheme.colorScheme.error, onDelete)
        }
    }
}
