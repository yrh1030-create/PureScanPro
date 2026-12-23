@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.detail

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.scanner.rememberDocumentScanLauncher
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.ChoiceDialog
import com.purescan.pro.ui.components.ConfirmDialog
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.TextInputDialog
import com.purescan.pro.ui.components.formatSize
import com.purescan.pro.ui.components.toast
import com.purescan.pro.ui.share.SendTo
import com.purescan.pro.ui.share.rememberShareActions
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.ShareUtils
import java.io.File

@Composable
fun DocumentDetailScreen(nav: NavController, vm: DocumentDetailViewModel = viewModel()) {
    val ctx = LocalContext.current
    val doc by vm.document.collectAsStateWithLifecycle()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val exportResult by vm.exportResult.collectAsStateWithLifecycle()
    val otherDocs by vm.otherDocs.collectAsStateWithLifecycle()

    val share = rememberShareActions()

    var pagerMode by rememberSaveable { mutableStateOf(false) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var currentPage by rememberSaveable { mutableIntStateOf(0) }

    var renameDialog by remember { mutableStateOf(false) }
    var categoryDialog by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var filterSheet by remember { mutableStateOf(false) }
    var exportSheet by remember { mutableStateOf(false) }
    var deleteDocDialog by remember { mutableStateOf(false) }
    var deletePagesIds by remember { mutableStateOf<List<Long>?>(null) }
    var reverseDialog by remember { mutableStateOf(false) }
    /** 选择页面后执行：handwriting / crop */
    var pickFor by remember { mutableStateOf<String?>(null) }
    var pendingInsert by remember { mutableStateOf<Int?>(null) }
    var pendingSave by remember { mutableStateOf<File?>(null) }
    var seenDoc by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }
    LaunchedEffect(doc) {
        if (doc != null) seenDoc = true else if (seenDoc) nav.popBackStack()
    }
    LaunchedEffect(pages) {
        val ids = pages.map { it.id }.toSet()
        selected = selected.intersect(ids)
        if (currentPage >= pages.size) currentPage = (pages.size - 1).coerceAtLeast(0)
    }

    // ---------------- 启动器 ----------------
    val scan = rememberDocumentScanLauncher(
        onResult = { uris -> vm.addScanned(uris, pendingInsert) },
        onFallback = { nav.navigate(Routes.camera(vm.docId, pendingInsert ?: -1)) }
    )
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) vm.addGallery(uris, pendingInsert)
    }

    fun saveTo(uri: Uri?) {
        val f = pendingSave ?: return
        pendingSave = null
        if (uri == null) return
        try {
            ShareUtils.copyFileToUri(ctx, f, uri)
            ctx.toast("已保存：${f.name}")
        } catch (e: Exception) {
            ctx.toast("保存失败：${e.message}")
        }
    }

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareUtils.MIME_PDF)) { saveTo(it) }
    val saveDocx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareUtils.MIME_DOCX)) { saveTo(it) }
    val saveXlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareUtils.MIME_XLSX)) { saveTo(it) }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareUtils.MIME_CSV)) { saveTo(it) }
    val saveJpg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ShareUtils.MIME_JPEG)) { saveTo(it) }
    val storagePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.saveToGallery() else ctx.toast("需要存储权限才能保存到相册")
    }

    fun saveAs(f: File) {
        pendingSave = f
        when (f.extension.lowercase()) {
            "pdf" -> savePdf.launch(f.name)
            "docx" -> saveDocx.launch(f.name)
            "xlsx" -> saveXlsx.launch(f.name)
            "csv" -> saveCsv.launch(f.name)
            else -> saveJpg.launch(f.name)
        }
    }

    // ---------------- 目标页面计算 ----------------
    fun selectedIdsOrdered() = pages.filter { it.id in selected }.map { it.id }
    fun currentId(): Long? = pages.getOrNull(currentPage)?.id
    fun singlePageId(): Long? = when {
        selectMode && selected.size == 1 -> selected.first()
        pagerMode -> currentId()
        pages.size == 1 -> pages[0].id
        else -> null
    }
    fun anchorIndex(): Int? = when {
        selectMode && selected.size == 1 -> pages.indexOfFirst { it.id == selected.first() }.takeIf { it >= 0 }
        pagerMode -> currentPage
        else -> null
    }
    fun defaultTargets(): List<Long> = when {
        selectMode && selected.isNotEmpty() -> selectedIdsOrdered()
        pagerMode -> listOfNotNull(currentId())
        else -> pages.map { it.id }
    }
    fun openSinglePageTool(tool: String) {
        val id = singlePageId()
        if (id == null) pickFor = tool
        else nav.navigate(if (tool == "hw") Routes.handwriting(id) else Routes.crop(id))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                title = {
                    Row(
                        Modifier.clickable { renameDialog = true },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(doc?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.Default.Edit, "重命名", Modifier.size(16.dp).padding(start = 2.dp), tint = MaterialTheme.colorScheme.outline)
                    }
                },
                actions = {
                    IconButton(onClick = { pagerMode = !pagerMode }) {
                        Icon(if (pagerMode) Icons.Default.GridView else Icons.Default.ViewCarousel, if (pagerMode) "网格排序" else "大图浏览")
                    }
                    IconButton(onClick = { reverseDialog = true }, enabled = pages.size > 1) { Icon(Icons.Default.SwapVert, "一键倒序") }
                    IconButton(onClick = {
                        selectMode = !selectMode
                        if (!selectMode) selected = emptySet()
                        if (selectMode) pagerMode = false
                    }) {
                        Icon(if (selectMode) Icons.Default.Close else Icons.Default.Checklist, "多选管理")
                    }
                    Box {
                        IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                        DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                            DropdownMenuItem(text = { Text("AI 增强 开 / 关") }, onClick = { moreMenu = false; vm.toggleAi(defaultTargets()) })
                            DropdownMenuItem(text = { Text("修改分类标签") }, onClick = { moreMenu = false; categoryDialog = true })
                            DropdownMenuItem(text = { Text("查看 / 校对识别文字") }, onClick = { moreMenu = false; nav.navigate(Routes.ocr(vm.docId)) })
                            DropdownMenuItem(text = { Text("重新裁剪页面") }, onClick = { moreMenu = false; openSinglePageTool("crop") })
                            DropdownMenuItem(text = { Text("合并其他文档到此") }, onClick = { moreMenu = false; vm.loadOtherDocs() })
                            DropdownMenuItem(text = { Text("删除文档", color = MaterialTheme.colorScheme.error) }, onClick = { moreMenu = false; deleteDocDialog = true })
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Box {
                        ToolButton(Icons.Default.AddAPhoto, "追加/插页") { addMenu = true }
                        DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                            val anchor = anchorIndex()
                            DropdownMenuItem(text = { Text("扫描追加到末尾") }, onClick = { addMenu = false; pendingInsert = null; scan(0) })
                            DropdownMenuItem(text = { Text("从相册追加到末尾") }, onClick = { addMenu = false; pendingInsert = null; gallery.launch("image/*") })
                            if (anchor != null) {
                                DropdownMenuItem(text = { Text("扫描插入到第 ${anchor + 1} 页之后") }, onClick = { addMenu = false; pendingInsert = anchor + 1; scan(0) })
                                DropdownMenuItem(text = { Text("从相册插入到第 ${anchor + 1} 页之后") }, onClick = { addMenu = false; pendingInsert = anchor + 1; gallery.launch("image/*") })
                            } else {
                                DropdownMenuItem(
                                    text = { Text("插页：先进入大图浏览或单选一页", color = MaterialTheme.colorScheme.outline) },
                                    onClick = { addMenu = false }, enabled = false
                                )
                            }
                        }
                    }
                    ToolButton(Icons.Default.CleaningServices, "去手写") { openSinglePageTool("hw") }
                    ToolButton(Icons.Default.Send, "发微信") { if (pages.isEmpty()) ctx.toast("没有页面") else share.pdf(listOf(vm.docId), SendTo.WECHAT) }
                    ToolButton(Icons.Default.Tune, "滤镜") { filterSheet = true }
                    ToolButton(Icons.Default.TextFields, "文字") { nav.navigate(Routes.ocr(vm.docId)) }
                    ToolButton(Icons.Default.IosShare, "更多导出") { if (pages.isEmpty()) ctx.toast("没有页面可导出") else exportSheet = true }
                }
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            // 信息栏 / 多选操作栏
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectMode) {
                    Text("已选 ${selected.size} 页", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { selected = if (selected.size == pages.size) emptySet() else pages.map { it.id }.toSet() }) {
                        Icon(Icons.Default.SelectAll, "全选")
                    }
                    IconButton(onClick = { vm.rotate(selectedIdsOrdered(), -90) }, enabled = selected.isNotEmpty()) { Icon(Icons.Default.Rotate90DegreesCcw, "左旋 90°") }
                    IconButton(onClick = { vm.rotate(selectedIdsOrdered(), 90) }, enabled = selected.isNotEmpty()) { Icon(Icons.Default.Rotate90DegreesCcw, "右旋 90°", Modifier.graphicsLayer(scaleX = -1f)) }
                    TextButton(onClick = { vm.rotate(selectedIdsOrdered(), 180) }, enabled = selected.isNotEmpty()) { Text("180°") }
                    IconButton(onClick = { deletePagesIds = selectedIdsOrdered() }, enabled = selected.isNotEmpty()) {
                        Icon(Icons.Default.Delete, "删除", tint = if (selected.isNotEmpty()) MaterialTheme.colorScheme.error else Color.Gray)
                    }
                } else {
                    AssistChip(onClick = { categoryDialog = true }, label = { Text(doc?.category?.ifEmpty { "未分类" } ?: "未分类") })
                    Spacer(Modifier.width(10.dp))
                    Text("共 ${pages.size} 页", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.weight(1f))
                    if (!pagerMode && pages.size > 1) {
                        Text("长按拖动调整顺序", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            if (pages.isEmpty()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("暂无页面", color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { pendingInsert = null; scan(0) }) { Text("开始扫描") }
                }
            } else if (pagerMode) {
                PagerView(
                    pages = pages,
                    startPage = currentPage,
                    onPageChanged = { currentPage = it },
                    onRotate = { id, d -> vm.rotate(listOf(id), d) },
                    onRetake = { nav.navigate(Routes.camera(vm.docId, retake = it)) },
                    onCrop = { nav.navigate(Routes.crop(it)) },
                    onHandwriting = { nav.navigate(Routes.handwriting(it)) },
                    onDelete = { deletePagesIds = listOf(it) },
                    modifier = Modifier.weight(1f)
                )
            } else {
                ReorderablePageGrid(
                    pages = pages,
                    selectMode = selectMode,
                    selected = selected,
                    onClick = { p, idx ->
                        if (selectMode) {
                            selected = if (p.id in selected) selected - p.id else selected + p.id
                        } else {
                            currentPage = idx
                            pagerMode = true
                        }
                    },
                    onRotate = { p -> vm.rotate(listOf(p.id), 90) },
                    onReorder = { ids -> vm.reorder(ids) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // ---------------- 对话框 / 面板 ----------------
    if (renameDialog) {
        TextInputDialog("重命名文档", doc?.title ?: "", onConfirm = { vm.rename(it); renameDialog = false }, onDismiss = { renameDialog = false })
    }
    if (categoryDialog) {
        ChoiceDialog(
            title = "修改分类标签",
            options = listOf("") + categories.map { it.name },
            selected = doc?.category ?: "",
            label = { if (it.isEmpty()) "未分类" else it },
            onPick = { vm.setCategory(it); categoryDialog = false },
            onDismiss = { categoryDialog = false }
        )
    }
    if (reverseDialog) {
        ConfirmDialog("一键反转页序", "将全部 ${pages.size} 页的顺序完全倒过来（适合从最后一页往前扫的资料）。", "反转",
            onConfirm = { vm.reverse(); reverseDialog = false }, onDismiss = { reverseDialog = false })
    }
    deletePagesIds?.let { ids ->
        ConfirmDialog("删除页面", "确定删除选中的 ${ids.size} 页吗？", "删除",
            onConfirm = {
                vm.deletePages(ids)
                selected = selected - ids.toSet()
                deletePagesIds = null
            },
            onDismiss = { deletePagesIds = null })
    }
    if (deleteDocDialog) {
        ConfirmDialog("删除文档", "确定删除「${doc?.title}」及其全部 ${pages.size} 页吗？此操作不可恢复。", "删除",
            onConfirm = { deleteDocDialog = false; vm.deleteDocument { nav.popBackStack() } },
            onDismiss = { deleteDocDialog = false })
    }
    otherDocs?.let { others ->
        if (others.isEmpty()) {
            LaunchedEffect(others) { ctx.toast("没有其他文档"); vm.otherDocs.value = null }
        } else {
            ChoiceDialog(
                title = "选择要合并进来的文档（追加到末尾，原文档将被移除）",
                options = others,
                selected = null,
                label = { "${it.doc.title}（${it.pageCount} 页）" },
                onPick = { vm.mergeFrom(it.doc.id); vm.otherDocs.value = null },
                onDismiss = { vm.otherDocs.value = null }
            )
        }
    }
    pickFor?.let { tool ->
        PagePickerDialog(
            title = if (tool == "hw") "选择要去手写的页面" else "选择要重新裁剪的页面",
            pages = pages,
            onPick = { id ->
                pickFor = null
                nav.navigate(if (tool == "hw") Routes.handwriting(id) else Routes.crop(id))
            },
            onDismiss = { pickFor = null }
        )
    }
    if (filterSheet) {
        val scopes = buildList {
            if (pagerMode) add(Scope.CURRENT)
            if (selectMode && selected.isNotEmpty()) add(Scope.SELECTED)
            add(Scope.ALL)
        }
        val ref = when {
            selectMode && selected.isNotEmpty() -> pages.firstOrNull { it.id in selected }
            pagerMode -> pages.getOrNull(currentPage)
            else -> pages.firstOrNull()
        }
        FilterSheet(
            initialFilter = FilterType.of(ref?.filterType),
            initialScanSim = ref?.scanSim ?: false,
            scopes = scopes,
            defaultScope = scopes.first(),
            selectedCount = selected.size,
            onApply = { f, sim, scope ->
                val ids = when (scope) {
                    Scope.CURRENT -> listOfNotNull(currentId())
                    Scope.SELECTED -> selectedIdsOrdered()
                    Scope.ALL -> pages.map { it.id }
                }
                vm.setFilter(ids, f, sim)
                filterSheet = false
            },
            onDismiss = { filterSheet = false }
        )
    }
    if (exportSheet) {
        ExportSheet(
            pageCount = pages.size,
            onPdf = { exportSheet = false; vm.exportPdf(it) },
            onWord = { exportSheet = false; vm.exportWord(it) },
            onExcel = { exportSheet = false; vm.exportExcel() },
            onSaveGallery = {
                exportSheet = false
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                ) storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else vm.saveToGallery()
            },
            onShareImages = { exportSheet = false; vm.shareImages() },
            onDismiss = { exportSheet = false }
        )
    }
    exportResult?.let { r ->
        AlertDialog(
            onDismissRequest = { vm.exportResult.value = null },
            title = { Text(r.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                    if (r.files.size <= 3) {
                        r.files.forEach { f ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(formatSize(f.length()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                }
                                TextButton(onClick = { ShareUtils.shareFiles(ctx, listOf(f)) }) { Text("分享") }
                                TextButton(onClick = { saveAs(f) }) { Text("另存为") }
                            }
                        }
                    } else {
                        Text("共 ${r.files.size} 个文件，合计 ${formatSize(r.files.sumOf { it.length() })}")
                    }
                }
            },
            confirmButton = {
                if (r.files.size > 3) TextButton(onClick = { ShareUtils.shareFiles(ctx, r.files) }) { Text("全部分享") }
            },
            dismissButton = { TextButton(onClick = { vm.exportResult.value = null }) { Text("关闭") } }
        )
    }
    busy?.let { BusyDialog(it) }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PagerView(
    pages: List<com.purescan.pro.data.PageEntity>,
    startPage: Int,
    onPageChanged: (Int) -> Unit,
    onRotate: (Long, Int) -> Unit,
    onRetake: (Long) -> Unit,
    onCrop: (Long) -> Unit,
    onHandwriting: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberPagerState(initialPage = startPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) { pages.size }
    LaunchedEffect(state.currentPage) { onPageChanged(state.currentPage) }
    Column(modifier) {
        HorizontalPager(
            state = state,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            key = { pages.getOrNull(it)?.id ?: it.toLong() }
        ) { idx ->
            val p = pages.getOrNull(idx) ?: return@HorizontalPager
            var showOriginal by remember(p.id) { mutableStateOf(false) }
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(12.dp)
                    .pointerInput(p.id) {
                        detectTapGestures(
                            onLongPress = { showOriginal = true },
                            onPress = {
                                tryAwaitRelease()
                                showOriginal = false
                            }
                        )
                    }
            ) {
                PageImage(
                    if (showOriginal) p.originalPath else p.imagePath,
                    p.rotationDegrees,
                    Modifier.fillMaxSize(),
                    sizePx = 2000
                )
                if (p.isProcessing) CircularProgressIndicator(Modifier.align(Alignment.Center))
                Surface(
                    color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(4.dp)
                ) {
                    Text(
                        if (showOriginal) "原图（松开查看处理后）" else "长按对比原图",
                        color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
            }
        }
        val cur = pages.getOrNull(state.currentPage)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { cur?.let { onRotate(it.id, -90) } }) { Icon(Icons.Default.Rotate90DegreesCcw, "左旋 90°") }
            IconButton(onClick = { cur?.let { onRotate(it.id, 90) } }) { Icon(Icons.Default.Rotate90DegreesCcw, "右旋 90°", Modifier.graphicsLayer(scaleX = -1f)) }
            Text("${state.currentPage + 1} / ${pages.size}", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { cur?.let { onRetake(it.id) } }) { Text("重拍") }
            IconButton(onClick = { cur?.let { onCrop(it.id) } }) { Icon(Icons.Default.Crop, "重新裁剪") }
            IconButton(onClick = { cur?.let { onHandwriting(it.id) } }) { Icon(Icons.Default.CleaningServices, "去手写") }
            IconButton(onClick = { cur?.let { onDelete(it.id) } }) { Icon(Icons.Default.Delete, "删除", tint = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun PagePickerDialog(
    title: String,
    pages: List<com.purescan.pro.data.PageEntity>,
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp) {
            Column(Modifier.padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.height(420.dp),
                    contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                        Box(
                            Modifier
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFE9EDF3))
                                .clickable { onPick(p.id) }
                        ) {
                            PageImage(p.imagePath, p.rotationDegrees, Modifier.fillMaxSize(), sizePx = 240)
                            Text(
                                "${i + 1}", color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .padding(horizontal = 6.dp)
                            )
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("取消") }
            }
        }
    }
}
