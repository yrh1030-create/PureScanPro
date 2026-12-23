package com.purescan.pro.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.purescan.pro.utils.NPoint
import com.purescan.pro.utils.Quad
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 四角手动微调编辑器：拖动角点，带局部放大镜辅助。
 * 坐标全部是相对图片的归一化坐标。
 */
@Composable
fun CropEditor(
    bitmap: ImageBitmap,
    initial: Quad,
    autoQuad: Quad?,
    title: String = "调整裁剪区域",
    confirmText: String = "确定",
    onConfirm: (Quad) -> Unit,
    onCancel: () -> Unit,
) {
    var quad by remember(bitmap, initial) { mutableStateOf(initial) }
    var active by remember { mutableIntStateOf(-1) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    val primary = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val handleR = with(density) { 11.dp.toPx() }
    val touchR = with(density) { 44.dp.toPx() }
    val magR = with(density) { 58.dp.toPx() }
    val pad = with(density) { 28.dp.toPx() }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Text(
            title, color = Color.White, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(16.dp)
        )
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            val scale = min((cw - 2 * pad) / bw, (ch - 2 * pad) / bh)
            val dw = bw * scale
            val dh = bh * scale
            val left = (cw - dw) / 2f
            val top = (ch - dh) / 2f
            fun toScreen(p: NPoint) = Offset(left + p.x * dw, top + p.y * dh)

            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(bitmap, cw, ch) {
                        detectDragGestures(
                            onDragStart = { pos ->
                                var best = -1
                                var bd = Float.MAX_VALUE
                                quad.points.forEachIndexed { i, p ->
                                    val s = toScreen(p)
                                    val d = hypot(s.x - pos.x, s.y - pos.y)
                                    if (d < bd) { bd = d; best = i }
                                }
                                active = if (bd <= touchR) best else -1
                                if (active >= 0) dragPos = toScreen(quad.points[active])
                            },
                            onDrag = { change, amount ->
                                if (active >= 0) {
                                    change.consume()
                                    dragPos += amount
                                    val nx = ((dragPos.x - left) / dw).coerceIn(0f, 1f)
                                    val ny = ((dragPos.y - top) / dh).coerceIn(0f, 1f)
                                    quad = quad.with(active, NPoint(nx, ny))
                                }
                            },
                            onDragEnd = { active = -1 },
                            onDragCancel = { active = -1 },
                        )
                    }
            ) {
                drawImage(
                    bitmap,
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(dw.roundToInt(), dh.roundToInt())
                )
                val pts = quad.points.map { toScreen(it) }
                val quadPath = Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    for (i in 1..3) lineTo(pts[i].x, pts[i].y)
                    close()
                }
                val mask = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(left, top, left + dw, top + dh))
                    addPath(quadPath)
                }
                drawPath(mask, Color.Black.copy(alpha = 0.5f))
                drawPath(quadPath, primary, style = Stroke(width = 2.5.dp.toPx()))
                pts.forEachIndexed { i, p ->
                    drawCircle(Color.White, radius = handleR, center = p)
                    drawCircle(if (i == active) Color(0xFFFFC107) else primary, radius = handleR, center = p, style = Stroke(3.dp.toPx()))
                }
                // 放大镜
                if (active >= 0) {
                    val p = quad.points[active]
                    val sp = pts[active]
                    val onLeft = sp.x > size.width / 2f || sp.y > magR * 3
                    val center = Offset(if (onLeft) magR + 16f else size.width - magR - 16f, magR + 16f)
                    val zoom = 3f
                    val srcSize = max(8f, 2 * magR / (scale * zoom))
                    val sx = (p.x * bw - srcSize / 2f).coerceIn(0f, max(0f, bw - srcSize))
                    val sy = (p.y * bh - srcSize / 2f).coerceIn(0f, max(0f, bh - srcSize))
                    val srcW = min(srcSize, bw)
                    val srcH = min(srcSize, bh)
                    val circle = Path().apply { addOval(Rect(center, magR)) }
                    clipPath(circle) {
                        drawRect(Color.Black, topLeft = Offset(center.x - magR, center.y - magR), size = androidx.compose.ui.geometry.Size(2 * magR, 2 * magR))
                        drawImage(
                            bitmap,
                            srcOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
                            srcSize = IntSize(max(1, srcW.roundToInt()), max(1, srcH.roundToInt())),
                            dstOffset = IntOffset((center.x - magR).roundToInt(), (center.y - magR).roundToInt()),
                            dstSize = IntSize((2 * magR).roundToInt(), (2 * magR).roundToInt())
                        )
                    }
                    drawCircle(Color.White, radius = magR, center = center, style = Stroke(2.dp.toPx()))
                    // 十字准星（角点在放大镜中的实际位置）
                    val k = 2 * magR / srcSize
                    val cx = center.x - magR + (p.x * bw - sx) * k
                    val cy = center.y - magR + (p.y * bh - sy) * k
                    drawLine(primary, Offset(cx - 14f, cy), Offset(cx + 14f, cy), strokeWidth = 3f)
                    drawLine(primary, Offset(cx, cy - 14f), Offset(cx, cy + 14f), strokeWidth = 3f)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCancel) {
                Icon(Icons.Default.Close, null, tint = Color.White)
                Text(" 取消", color = Color.White)
            }
            TextButton(onClick = { quad = Quad.FULL }) {
                Icon(Icons.Default.CropFree, null, tint = Color.White)
                Text(" 全图", color = Color.White)
            }
            TextButton(onClick = { autoQuad?.let { quad = it } }, enabled = autoQuad != null) {
                Icon(Icons.Default.AutoFixHigh, null, tint = if (autoQuad != null) Color.White else Color.Gray)
                Text(" 自动", color = if (autoQuad != null) Color.White else Color.Gray)
            }
            Button(onClick = { onConfirm(quad.normalized()) }) {
                Icon(Icons.Default.Check, null)
                Text(" $confirmText")
            }
        }
        Box(Modifier.padding(bottom = 4.dp))
    }
}
