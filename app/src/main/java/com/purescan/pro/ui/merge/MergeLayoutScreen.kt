@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.merge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.BusyState
import com.purescan.pro.ui.components.CropEditor
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 证件 / 发票拼页预览页：实时预览 A4 白纸排版，支持互换位置、单张重拍、防盗水印。
 */
@Composable
fun MergeLayoutScreen(nav: NavController, vm: MergeViewModel = viewModel()) {
    val ctx = LocalContext.current
    val slots by vm.slots.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val wmOn by vm.watermarkOn.collectAsStateWithLifecycle()
    val wmText by vm.watermarkText.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val crop by vm.cropState.collectAsStateWithLifecycle()
    val autoNext by vm.autoNextSlot.collectAsStateWithLifecycle()

    // 接收相机单张拍摄结果
    val entry = remember(nav) { nav.currentBackStackEntry }
    val resultFlow: StateFlow<String?> = remember(entry) {
        entry?.savedStateHandle?.getStateFlow<String?>(Routes.CAMERA_RESULT, null) ?: MutableStateFlow(null)
    }
    val cameraResult by resultFlow.collectAsStateWithLifecycle()
    LaunchedEffect(cameraResult) {
        val p = cameraResult ?: return@LaunchedEffect
        vm.onCameraResult(p)
        entry?.savedStateHandle?.set(Routes.CAMERA_RESULT, null)
    }

    val frame = vm.mode.card?.aspect ?: 0f
    fun openCamera(slot: Int) {
        vm.pendingSlot = slot
        nav.navigate(Routes.camera(single = true, frame = frame))
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.loadFromGallery(uri)
    }

    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }
    // 分步引导：正面拍完自动进入反面拍摄
    LaunchedEffect(autoNext) {
        val next = autoNext ?: return@LaunchedEffect
        vm.autoNextSlot.value = null
        ctx.toast("请翻转证件，拍摄${vm.mode.slotLabel(next)}")
        delay(500)
        openCamera(next)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text(if (vm.mode.isCard) "证件合拼" else "财务拼页") },
            )
        },
        bottomBar = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(12.dp)
            ) {
                Button(
                    onClick = { vm.save { id -> nav.popBackStack(); nav.navigate(Routes.done(id)) } },
                    enabled = slots.any { it != null } && !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("生成 A4 并保存") }
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Text(vm.mode.label, style = MaterialTheme.typography.titleSmall)
            if (vm.mode.card != null && vm.mode.card.aspect > 0f) {
                Text(
                    "按真实尺寸 ${vm.mode.card.widthMm}mm × ${vm.mode.card.heightMm}mm 1:1 排版到 A4，打印即为原大",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(Modifier.height(10.dp))
            // A4 预览
            Box(
                Modifier
                    .fillMaxWidth(0.72f)
                    .aspectRatio(210f / 297f)
                    .align(Alignment.CenterHorizontally)
                    .border(1.dp, Color(0x33000000))
                    .background(Color.White)
            ) {
                val img = preview
                if (img != null) {
                    Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
            Spacer(Modifier.height(14.dp))
            // 槽位
            slots.forEachIndexed { i, path ->
                Card(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(72.dp, 54.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFE9EDF3)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (path != null) PageImage(path, 0, Modifier.fillMaxSize(), sizePx = 240, contentScale = ContentScale.Crop)
                            else Text("空", color = Color.Gray)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(vm.mode.slotLabel(i), style = MaterialTheme.typography.titleSmall)
                            Text(if (path == null) "未添加" else "已添加，可重拍", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        IconButton(onClick = { openCamera(i) }) { Icon(Icons.Default.CameraAlt, "拍摄") }
                        IconButton(onClick = { vm.pendingSlot = i; gallery.launch("image/*") }) { Icon(Icons.Default.PhotoLibrary, "相册") }
                        if (i > 0) IconButton(onClick = { vm.swap(i, i - 1) }) { Icon(Icons.Default.ChevronLeft, "前移") }
                        if (path != null) IconButton(onClick = { vm.clearSlot(i) }) { Icon(Icons.Default.Close, "清除") }
                    }
                }
            }
            if (slots.size == 2) {
                OutlinedButton(onClick = { vm.swap(0, 1) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Default.SwapVert, null)
                    Text(" 一键互换上下位置")
                }
            }
            Spacer(Modifier.height(12.dp))
            // 防盗水印
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("防盗水印")
                    Text("半透明斜向平铺，防止证件被挪作他用", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(checked = wmOn, onCheckedChange = { vm.watermarkOn.value = it })
            }
            if (wmOn) {
                OutlinedTextField(
                    value = wmText, onValueChange = { vm.watermarkText.value = it },
                    label = { Text("水印文字") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    crop?.let { c ->
        Dialog(onDismissRequest = { vm.cancelCrop() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CropEditor(
                bitmap = c.bitmap,
                initial = c.initial,
                autoQuad = c.auto,
                confirmText = "使用",
                onConfirm = { vm.applyCrop(it) },
                onCancel = { vm.cancelCrop() }
            )
        }
    }
    if (busy) BusyDialog(BusyState("处理中…"))
}
