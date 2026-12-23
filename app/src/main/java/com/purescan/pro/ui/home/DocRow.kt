@file:OptIn(ExperimentalFoundationApi::class)

package com.purescan.pro.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.theme.WeChatGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 列表里对一份文档能做的事 */
class DocActions(
    val open: (DocumentWithInfo) -> Unit,
    val toggle: (DocumentWithInfo) -> Unit,
    val wechat: (DocumentWithInfo) -> Unit,
    val word: (DocumentWithInfo) -> Unit,
    val shareOther: (DocumentWithInfo) -> Unit,
    val rename: (DocumentWithInfo) -> Unit,
    val category: (DocumentWithInfo) -> Unit,
    val pin: (DocumentWithInfo) -> Unit,
    val delete: (DocumentWithInfo) -> Unit,
)

/** 长标题省略中间，保留开头和结尾（结尾往往才是“施工合同”“第19期”） */
fun shortTitle(t: String, max: Int = 14): String =
    if (t.length <= max) t else t.take((max + 1) / 2) + "…" + t.takeLast(max / 2)

fun formatDocTime(t: Long): String = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.CHINA).format(Date(t))

@Composable
private fun Thumb(d: DocumentWithInfo, busy: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape),
        contentAlignment = Alignment.Center
    ) {
        PageImage(d.coverPath, d.coverRotation ?: 0, Modifier.fillMaxSize(), sizePx = 300, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
    }
}

@Composable
private fun DocMenu(expanded: Boolean, dismiss: () -> Unit, d: DocumentWithInfo, a: DocActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = dismiss) {
        @Composable
        fun item(label: String, color: Color = Color.Unspecified, f: (DocumentWithInfo) -> Unit) =
            DropdownMenuItem(text = { Text(label, color = color) }, onClick = { dismiss(); f(d) })
        item("发送到微信") { a.wechat(it) }
        item("其他分享") { a.shareOther(it) }
        item("转 Word") { a.word(it) }
        item("改名") { a.rename(it) }
        item("改分类") { a.category(it) }
        item(if (d.doc.isPinned) "取消置顶" else "置顶") { a.pin(it) }
        item("删除", MaterialTheme.colorScheme.error) { a.delete(it) }
    }
}

@Composable
fun DocRow(
    d: DocumentWithInfo,
    organizing: Boolean,
    selected: Boolean,
    selecting: Boolean,
    showQuick: Boolean,
    actions: DocActions,
) {
    var menu by remember { mutableStateOf(false) }
    val busy = d.processingCount > 0
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { if (selecting) actions.toggle(d) else actions.open(d) },
                    onLongClick = { menu = true }
                )
                .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Thumb(d, busy, Modifier.size(68.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (d.doc.isPinned) {
                        Icon(Icons.Default.PushPin, "置顶", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        shortTitle(d.doc.title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val gray = MaterialTheme.colorScheme.outline
                    when {
                        busy -> Text("正在自动处理，剩 ${d.processingCount} 页", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        organizing -> Text("正在识别文字和标题…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        else -> {
                            Text(formatDocTime(d.doc.updatedAt), style = MaterialTheme.typography.bodyMedium, color = gray, maxLines = 1)
                            Text("  |  ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outlineVariant)
                            Icon(Icons.Outlined.FileCopy, "页数", Modifier.size(14.dp), tint = gray)
                            Text(" ${d.pageCount}", style = MaterialTheme.typography.bodyMedium, color = gray)
                            if (d.cloudSynced) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Default.CloudDone, "已传到网盘", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                DocMenu(menu, { menu = false }, d, actions)
            }
            Checkbox(
                checked = selected, onCheckedChange = { actions.toggle(d) },
                colors = CheckboxDefaults.colors(uncheckedColor = MaterialTheme.colorScheme.outlineVariant)
            )
        }
        if (showQuick) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickButton("发微信", WeChatGreen, Color.White, Modifier.weight(1f)) { actions.wechat(d) }
                QuickButton("转 Word", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f)) { actions.word(d) }
                QuickButton("其他分享", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f)) { actions.shareOther(d) }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun QuickButton(label: String, bg: Color, fg: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(label, color = fg, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium) }
}

@Composable
fun DocGridCell(d: DocumentWithInfo, organizing: Boolean, selected: Boolean, selecting: Boolean, actions: DocActions) {
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = { if (selecting) actions.toggle(d) else actions.open(d) },
                onLongClick = { menu = true }
            )
    ) {
        Box {
            Thumb(d, d.processingCount > 0, Modifier.fillMaxWidth().aspectRatio(0.76f))
            Checkbox(checked = selected, onCheckedChange = { actions.toggle(d) }, modifier = Modifier.align(Alignment.TopEnd))
            Surface(color = Color.Black.copy(alpha = 0.5f), shape = RoundedCornerShape(topStart = 8.dp), modifier = Modifier.align(Alignment.BottomEnd)) {
                Text("${d.pageCount} 页", color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(shortTitle(d.doc.title, 10), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            if (organizing) "正在识别标题…" else formatDocTime(d.doc.updatedAt).substring(5),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(bottom = 4.dp)
        )
        DocMenu(menu, { menu = false }, d, actions)
    }
}
