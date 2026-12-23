@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.handwriting

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.ui.Routes
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.BusyState
import com.purescan.pro.ui.components.toast
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 去手写精修页：自动去除 + 双指缩放画布 + 橡皮擦补擦 / 还原笔恢复 + 撤销重做 + 按住对比原图。
 */
@Composable
fun HandwritingRemovalScreen(nav: NavController, vm: HandwritingViewModel = viewModel()) {
    val ctx = LocalContext.current
    val original by vm.originalImage.collectAsStateWithLifecycle()
    val working by vm.workingImage.collectAsStateWithLifecycle()
    val version by vm.version.collectAsStateWithLifecycle()
    val processing by vm.processing.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val opts by vm.colorOpts.collectAsStateWithLifecycle()
    val sensitivity by vm.sensitivity.collectAsStateWithLifecycle()
    val tool by vm.tool.collectAsStateWithLifecycle()
    val brushDp by vm.brushDp.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()

    var showOriginal by remember { mutableStateOf(false) }
    var saveMenu by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current

    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("一键去手写") },
                actions = {
                    IconButton(onClick = { vm.undo() }, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "撤销") }
                    IconButton(onClick = { vm.redo() }, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "重做") }
                    // 按住对比原图
                    Box(
                        Modifier
                            .padding(horizontal = 4.dp)
                            .pointerInput(Unit) {
                                detectTapGestures(onPress = {
                                    showOriginal = true
                                    tryAwaitRelease()
                                    showOriginal = false
                                })
                            }
                            .padding(10.dp)
                    ) { Icon(Icons.Default.Compare, "按住对比原图") }
                    Box {
                        IconButton(onClick = { saveMenu = true }, enabled = !processing && working != null) { Icon(Icons.Default.Save, "保存") }
                        DropdownMenu(expanded = saveMenu, onDismissRequest = { saveMenu = false }) {
                            DropdownMenuItem(text = { Text("覆盖当前页") }, onClick = {
                                saveMenu = false
                                vm.save(false) { ctx.toast("已保存"); nav.popBackStack() }
                            })
                            DropdownMenuItem(text = { Text("另存为「空白表格」新文档") }, onClick = {
                                saveMenu = false
                                vm.save(true) { id ->
                                    ctx.toast("已另存为空白表格")
                                    if (id != null) {
                                        nav.popBackStack()
                                        nav.navigate(Routes.done(id))
                                    }
                                }
                            })
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF2B2F36))
                    .clipToBounds()
            ) {
                val img = working
                val cw = constraints.maxWidth.toFloat()
                val ch = constraints.maxHeight.toFloat()
                if (img != null) {
                    val bw = img.width.toFloat()
                    val bh = img.height.toFloat()
                    val fit = min(cw / bw, ch / bh) * 0.96f
                    val base = Offset((cw - bw * fit) / 2f, (ch - bh * fit) / 2f)
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(tool, img, cw, ch) {
                                fun toBitmap(p: Offset): Offset {
                                    val t = base + offset
                                    val s = fit * scale
                                    return Offset((p.x - t.x) / s, (p.y - t.y) / s)
                                }
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val radius = with(density) { brushDp.dp.toPx() } / (fit * scale)
                                    val start = toBitmap(down.position)
                                    var drawing = vm.strokeBegin(start.x, start.y, radius)
                                    var multi = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.filter { it.pressed }
                                        if (pressed.isEmpty()) break
                                        if (pressed.size >= 2) {
                                            if (drawing) {
                                                vm.strokeCancel()
                                                drawing = false
                                            }
                                            multi = true
                                            val zoom = event.calculateZoom()
                                            val pan = event.calculatePan()
                                            val c = event.calculateCentroid(useCurrent = true)
                                            val t = base + offset
                                            val newScale = (scale * zoom).coerceIn(1f, 10f)
                                            val z = newScale / scale
                                            val newT = c - (c - t) * z + pan
                                            scale = newScale
                                            offset = newT - base
                                            event.changes.forEach { it.consume() }
                                        } else if (!multi) {
                                            val chg = pressed[0]
                                            if (drawing) {
                                                val p = toBitmap(chg.position)
                                                vm.strokeMove(p.x, p.y)
                                            } else {
                                                offset += chg.positionChange()
                                            }
                                            chg.consume()
                                        }
                                    }
                                    if (drawing) vm.strokeEnd()
                                }
                            }
                    ) {
                        // 读取 version 以在每次涂抹后重绘
                        if (version < 0) return@Canvas
                        val shown = if (showOriginal) original ?: img else img
                        val t = base + offset
                        val s = fit * scale
                        drawImage(
                            shown,
                            dstOffset = IntOffset(t.x.roundToInt(), t.y.roundToInt()),
                            dstSize = IntSize((bw * s).roundToInt(), (bh * s).roundToInt())
                        )
                    }
                }
                if (showOriginal) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.6f), shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(8.dp)
                    ) { Text("原图", color = Color.White, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
                }
                if (processing) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("正在智能去除笔迹…", color = Color.White, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }

            // 控制面板
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HandwritingViewModel.Mode.entries.forEach { m ->
                            FilterChip(selected = mode == m, onClick = { vm.mode.value = m }, label = { Text(m.label) })
                        }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.run() }, enabled = !processing) { Text("重新处理") }
                    }
                    if (mode == HandwritingViewModel.Mode.COLOR) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OptBox("蓝/蓝黑", opts.blue) { vm.colorOpts.value = opts.copy(blue = it) }
                            OptBox("红笔/印章", opts.red) { vm.colorOpts.value = opts.copy(red = it) }
                            OptBox("铅笔", opts.pencil) { vm.colorOpts.value = opts.copy(pencil = it) }
                            OptBox("其他彩笔", opts.otherColors) { vm.colorOpts.value = opts.copy(otherColors = it) }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("清除强度", style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = sensitivity, onValueChange = { vm.sensitivity.value = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                            )
                            Text(
                                when {
                                    sensitivity >= 0.67f -> "强"
                                    sensitivity >= 0.34f -> "中"
                                    else -> "弱"
                                }, style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HandwritingViewModel.Tool.entries.forEach { t ->
                            FilterChip(selected = tool == t, onClick = { vm.tool.value = t }, label = { Text(t.label) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("画笔粗细", style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = brushDp, onValueChange = { vm.brushDp.value = it }, valueRange = 4f..60f,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )
                        Text("${brushDp.roundToInt()}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(28.dp))
                    }
                    Text(
                        "提示：双指缩放 / 平移画布；橡皮擦补擦残留笔迹，还原笔恢复被误删的表格线或印刷字。",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }
    if (saving) BusyDialog(BusyState("正在保存…"))
}

@Composable
private fun OptBox(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}
