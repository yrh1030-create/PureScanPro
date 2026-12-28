@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.detail

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.ChoiceDialog
import com.purescan.pro.ui.components.ConfirmDialog
import com.purescan.pro.ui.components.IconAction
import com.purescan.pro.ui.components.MenuRow
import com.purescan.pro.ui.components.MenuSheet
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.TextInputDialog
import com.purescan.pro.ui.components.WeChatButton
import com.purescan.pro.ui.components.formatSize
import com.purescan.pro.ui.components.toast
import com.purescan.pro.ui.share.SendTo
import com.purescan.pro.ui.share.rememberShareActions
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.PdfExportUtils
import com.purescan.pro.utils.PdfQuality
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

    /** 正在看大图 */
    var viewing by rememberSaveable { mutableStateOf(false) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var currentPage by rememberSaveable { mutableIntStateOf(0) }

    var renameDialog by remember { mutableStateOf(false) }
    var categoryDialog by remember { mutableStateOf(false) }
    /** 底部菜单：add / look / convert / more */
    var sheet by remember { mutableStateOf<String?>(null) }
    var deleteDocDialog by remember { mutableStateOf(false) }
    var deletePagesIds by remember { mutableStateOf<List<Long>?>(null) }
    var reverseDialog by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<File?>(null) }
    var seenDoc by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }
    LaunchedEffect(doc) {
        if (doc != null) seenDoc = true else if (seenDoc) nav.popBackStack()
    }
    LaunchedEffect(pages) {
        val ids = pages.map { it.id }.toSet()
        selected = selected.intersect(ids)
        if (pages.isEmpty()) viewing = false
        if (currentPage >= pages.size) currentPage = (pages.size - 1).coerceAtLeast(0)
    }

    // ---------------- 启动器 ----------------
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) vm.addGallery(uris, null)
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
        if (ok) share.saveToAlbum(vm.docId) else ctx.toast("需要存储权限才能保存到相册")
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

    fun scan() = nav.navigate(Routes.camera(vm.docId))
    fun album() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else share.saveToAlbum(vm.docId)
    }
    fun chosen() = pages.filter { it.id in selected }.map { it.id }
    fun leaveChoosing() {
        selectMode = false
        selected = emptySet()
    }
    BackHandler(enabled = viewing || selectMode) { if (viewing) viewing = false else leaveChoosing() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (viewing) viewing = false else if (selectMode) leaveChoosing() else nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                title = {
                    if (viewing) Text("第 ${currentPage + 1} 页，共 ${pages.size} 页")
                    else if (selectMode) Text("已选 ${selected.size} 页")
                    else Row(Modifier.clickable { renameDialog = true }, verticalAlignment = Alignment.CenterVertically) {
                        Text(doc?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.Default.Edit, "改名字", Modifier.size(22.dp).padding(start = 6.dp), tint = MaterialTheme.colorScheme.outline)
                    }
                },
                actions = {
                    if (selectMode) TextButton(onClick = { selected = if (selected.size == pages.size) emptySet() else pages.map { it.id }.toSet() }) {
                        Text(if (selected.size == pages.size) "全不选" else "全选")
                    }
                }
            )
        },
        bottomBar = {
            when {
                viewing -> {}
                selectMode -> ChooseBar(
                    enabled = selected.isNotEmpty(), onRotate = { vm.rotate(chosen(), 90) },
                    onDelete = { deletePagesIds = chosen() }, onDone = ::leaveChoosing
                )
                pages.isNotEmpty() -> DetailBar(
                    onWeChat = { share.pdf(listOf(vm.docId), SendTo.WECHAT) },
                    onAdd = { sheet = "add" }, onConvert = { sheet = "convert" }, onLook = { sheet = "look" }, onMore = { sheet = "more" }
                )
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            if (pages.isEmpty()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("这份文档还没有内容", color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = ::scan) { Text("去拍照") }
                }
            } else if (viewing) {
                PageView(
                    pages = pages,
                    startPage = currentPage,
                    onPageChanged = { currentPage = it },
                    actions = PageActions(
                        retake = { nav.navigate(Routes.camera(vm.docId, retake = it)) },
                        rotate = { vm.rotate(listOf(it), 90) },
                        crop = { nav.navigate(Routes.crop(it)) },
                        split = { vm.split(it) },
                        join = { vm.join(it) },
                        handwriting = { nav.navigate(Routes.handwriting(it)) },
                        look = { sheet = "look" },
                        delete = { deletePagesIds = listOf(it) },
                    ),
                    modifier = Modifier.weight(1f)
                )
            } else {
                Text(
                    if (selectMode) "点一下选中，再点一下取消" else if (pages.size > 1) "共 ${pages.size} 页，点开可重拍、分页；按住拖动能换顺序" else "点开可重拍、分页、切边",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )
                ReorderablePageGrid(
                    pages = pages,
                    selectMode = selectMode,
                    selected = selected,
                    onClick = { p, idx ->
                        if (selectMode) {
                            selected = if (p.id in selected) selected - p.id else selected + p.id
                        } else {
                            currentPage = idx
                            viewing = true
                        }
                    },
                    onReorder = { ids -> vm.reorder(ids) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    // ---------------- 底部菜单 ----------------
    fun close() { sheet = null }
    when (sheet) {
        "add" -> MenuSheet("加几页", ::close) {
            MenuRow(Icons.Default.CameraAlt, "接着拍", "加在最后面") { close(); scan() }
            MenuRow(Icons.Default.PhotoLibrary, "从相册选", "加在最后面") { close(); gallery.launch("image/*") }
        }
        "look" -> {
            // 看大图时只改这一页，否则整份一起改
            val ids = if (viewing) listOfNotNull(pages.getOrNull(currentPage)?.id) else pages.map { it.id }
            val on = pages.filter { it.id in ids }
            MenuSheet(if (viewing) "换效果（只改这一页）" else "换效果（整份一起改）", ::close) {
                val sim = on.isNotEmpty() && on.all { it.scanSim }
                LookMenu(on.map { FilterType.of(it.filterType) }.distinct().singleOrNull(), sim,
                    onPick = { close(); vm.setFilter(ids, it) }, onScanSim = { close(); vm.setScanSim(ids, !sim) })
            }
        }
        "convert" -> MenuSheet("转成什么", ::close) {
            ConvertMenu(
                ConvertActions(
                    word = { close(); vm.exportWord(true) },
                    excel = { close(); vm.exportExcel() },
                    pdf = { close(); vm.exportPdf(PdfExportUtils.Options(quality = PdfQuality.HIGH)) },
                    pdfNumbered = { close(); vm.exportPdf(PdfExportUtils.Options(pageNumbers = true)) },
                    wordPicture = { close(); vm.exportWord(false) },
                    images = { close(); vm.shareImages() },
                )
            )
        }
        "more" -> MenuSheet("更多", ::close) {
            MoreMenu(
                pages.size,
                MoreActions(
                    share = { close(); share.pdf(listOf(vm.docId), SendTo.OTHER) },
                    album = { close(); album() },
                    text = { close(); nav.navigate(Routes.ocr(vm.docId)) },
                    choose = { close(); selectMode = true },
                    reverse = { close(); vm.reverse() },
                    rename = { close(); renameDialog = true },
                    category = { close(); categoryDialog = true },
                    merge = { close(); vm.loadOtherDocs() },
                    delete = { close(); deleteDocDialog = true },
                )
            )
        }
    }

    // ---------------- 对话框 ----------------
    if (renameDialog) {
        TextInputDialog("改名字", doc?.title ?: "", onConfirm = { vm.rename(it); renameDialog = false }, onDismiss = { renameDialog = false })
    }
    if (categoryDialog) {
        ChoiceDialog(
            title = "放到哪个分类",
            options = listOf("") + categories.map { it.name },
            selected = doc?.category ?: "",
            label = { if (it.isEmpty()) "未分类" else it },
            onPick = { vm.setCategory(it); categoryDialog = false },
            onDismiss = { categoryDialog = false }
        )
    }
    deletePagesIds?.let { ids ->
        ConfirmDialog("删除", if (ids.size == 1) "删掉这一页？删了就找不回来了。" else "删掉选中的 ${ids.size} 页？删了就找不回来了。", "删除",
            onConfirm = {
                vm.deletePages(ids)
                deletePagesIds = null
                leaveChoosing()
            },
            onDismiss = { deletePagesIds = null })
    }
    if (deleteDocDialog) {
        ConfirmDialog("删除整份文档", "删除「${doc?.title}」（${pages.size} 页）？删了就找不回来了。", "删除",
            onConfirm = { deleteDocDialog = false; vm.deleteDocument { nav.popBackStack() } },
            onDismiss = { deleteDocDialog = false })
    }
    otherDocs?.let { others ->
        if (others.isEmpty()) {
            LaunchedEffect(others) { ctx.toast("没有其他文档"); vm.otherDocs.value = null }
        } else {
            ChoiceDialog(
                title = "把哪一份接到后面（那一份会并进来，不再单独保留）",
                options = others,
                selected = null,
                label = { "${it.doc.title}（${it.pageCount} 页）" },
                onPick = { vm.mergeFrom(it.doc.id); vm.otherDocs.value = null },
                onDismiss = { vm.otherDocs.value = null }
            )
        }
    }
    exportResult?.let { r ->
        AlertDialog(
            onDismissRequest = { vm.exportResult.value = null },
            title = { Text(r.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        r.files.singleOrNull()?.let { "${it.name}（${formatSize(it.length())}）" } ?: "共 ${r.files.size} 个文件，${formatSize(r.files.sumOf { it.length() })}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    r.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                    Spacer(Modifier.height(2.dp))
                    WeChatButton { if (!ShareUtils.shareToWeChat(ctx, r.files)) ShareUtils.shareFiles(ctx, r.files) }
                    OutlinedButton(onClick = { ShareUtils.shareFiles(ctx, r.files) }, modifier = Modifier.fillMaxWidth()) { Text("发到其他地方") }
                    if (r.files.size == 1) OutlinedButton(onClick = { saveAs(r.files[0]) }, modifier = Modifier.fillMaxWidth()) { Text("存到手机文件夹") }
                }
            },
            confirmButton = { TextButton(onClick = { vm.exportResult.value = null }) { Text("关闭") } },
        )
    }
    busy?.let { BusyDialog(it) }
}

/** 文档页底部：一个大按钮 + 四个常用功能 */
@Composable
fun DetailBar(onWeChat: () -> Unit, onAdd: () -> Unit, onConvert: () -> Unit, onLook: () -> Unit, onMore: () -> Unit) {
    Surface(shadowElevation = 8.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
        ) {
            WeChatButton(onClick = onWeChat)
            Row(Modifier.fillMaxWidth()) {
                val m = Modifier.weight(1f)
                IconAction(Icons.Default.AddAPhoto, "加几页", m, onClick = onAdd)
                IconAction(Icons.Default.Description, "转 Word 等", m, onClick = onConvert)
                IconAction(Icons.Default.AutoAwesome, "换效果", m, onClick = onLook)
                IconAction(Icons.Default.MoreHoriz, "更多", m, onClick = onMore)
            }
        }
    }
}

@Composable
private fun ChooseBar(enabled: Boolean, onRotate: () -> Unit, onDelete: () -> Unit, onDone: () -> Unit) {
    Surface(shadowElevation = 8.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            val m = Modifier.weight(1f)
            IconAction(Icons.Default.RotateRight, "转方向", m, enabled = enabled, onClick = onRotate)
            IconAction(Icons.Default.Delete, "删除", m, tint = MaterialTheme.colorScheme.error, enabled = enabled, onClick = onDelete)
            IconAction(Icons.Default.Check, "好了", m, onClick = onDone)
        }
    }
}

/** 对一页能做的事，参数都是页面 id */
class PageActions(
    val retake: (Long) -> Unit, val rotate: (Long) -> Unit, val crop: (Long) -> Unit, val split: (Long) -> Unit, val join: (Long) -> Unit,
    val handwriting: (Long) -> Unit, val look: (Long) -> Unit, val delete: (Long) -> Unit,
)

/** 看大图：左右滑动翻页，下面的按钮只对这一页起作用 */
@Composable
fun PageView(
    pages: List<PageEntity>,
    startPage: Int,
    onPageChanged: (Int) -> Unit,
    actions: PageActions,
    modifier: Modifier = Modifier,
) {
    val state = rememberPagerState(initialPage = startPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) { pages.size }
    LaunchedEffect(state.currentPage) { onPageChanged(state.currentPage) }
    Column(modifier) {
        HorizontalPager(
            state = state,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant),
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
            }
        }
        val cur = pages.getOrNull(state.currentPage)
        val pair = cur != null && (cur.splitOf != null || pages.any { it.splitOf == cur.id })
        val free = cur != null && !cur.isProcessing
        fun run(f: (Long) -> Unit): () -> Unit = { cur?.let { f(it.id) } }
        Surface(shadowElevation = 8.dp) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(Modifier.fillMaxWidth()) {
                    val m = Modifier.weight(1f)
                    IconAction(Icons.Default.CameraAlt, "重拍", m, enabled = free, onClick = run(actions.retake))
                    if (pair) IconAction(Icons.Default.CallMerge, "合回一页", m, enabled = free, onClick = run(actions.join))
                    else IconAction(Icons.Default.VerticalSplit, "分成两页", m, enabled = free, onClick = run(actions.split))
                    IconAction(Icons.Default.Crop, "切边", m, enabled = free, onClick = run(actions.crop))
                    IconAction(Icons.Default.RotateRight, "转方向", m, onClick = run(actions.rotate))
                }
                Row(Modifier.fillMaxWidth()) {
                    val m = Modifier.weight(1f)
                    IconAction(Icons.Default.AutoAwesome, "换效果", m, enabled = free, onClick = run(actions.look))
                    IconAction(Icons.Default.AutoFixHigh, "去手写", m, enabled = free, onClick = run(actions.handwriting))
                    IconAction(Icons.Default.Delete, "删这页", m, tint = MaterialTheme.colorScheme.error, onClick = run(actions.delete))
                    Spacer(m)
                }
            }
        }
    }
}
