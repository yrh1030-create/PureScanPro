@file:OptIn(ExperimentalFoundationApi::class)

package com.purescan.pro.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.purescan.pro.ui.components.MenuRow
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.theme.WeChatGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 列表里对一份文档能做的事 */
class DocActions(
    val open: (DocumentWithInfo) -> Unit,
    /** 选中 / 取消（多选时） */
    val toggle: (DocumentWithInfo) -> Unit,
    val wechat: (DocumentWithInfo) -> Unit,
    /** 弹出这份文档的菜单 */
    val menu: (DocumentWithInfo) -> Unit,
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

/** 一份文档的菜单 */
@Composable
fun DocMenu(
    d: DocumentWithInfo, onWeChat: () -> Unit, onWord: () -> Unit, onShare: () -> Unit, onRename: () -> Unit,
    onCategory: () -> Unit, onPin: () -> Unit, onSelect: () -> Unit, onDelete: () -> Unit,
) {
    MenuRow(Icons.Default.Send, "发送到微信", tint = WeChatGreen, onClick = onWeChat)
    MenuRow(Icons.Default.IosShare, "发到其他地方", onClick = onShare)
    MenuRow(Icons.Default.Description, "转成 Word", onClick = onWord)
    MenuRow(Icons.Default.Edit, "改名字", onClick = onRename)
    MenuRow(Icons.Default.Label, "换分类", onClick = onCategory)
    MenuRow(Icons.Default.PushPin, if (d.doc.isPinned) "不再置顶" else "放到最前面", onClick = onPin)
    MenuRow(Icons.Default.Checklist, "选多份", "一起发送、合并成一份、一起删除", onClick = onSelect)
    MenuRow(Icons.Default.Delete, "删除", tint = MaterialTheme.colorScheme.error, onClick = onDelete)
}

@Composable
fun DocRow(
    d: DocumentWithInfo,
    organizing: Boolean,
    selected: Boolean,
    selecting: Boolean,
    actions: DocActions,
) {
    val busy = d.processingCount > 0
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { if (selecting) actions.toggle(d) else actions.open(d) },
                    onLongClick = { actions.menu(d) }
                )
                .padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Thumb(d, busy, Modifier.size(64.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (d.doc.isPinned) {
                        Icon(Icons.Default.PushPin, "置顶", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        shortTitle(d.doc.title, 12), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val gray = MaterialTheme.colorScheme.outline
                    when {
                        busy -> Text("处理中，剩 ${d.processingCount} 页", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        organizing -> Text("正在认字、起名…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        else -> {
                            Text(formatDocTime(d.doc.updatedAt).substring(5, 10), style = MaterialTheme.typography.bodyMedium, color = gray, maxLines = 1)
                            Text("   ${d.pageCount} 页", style = MaterialTheme.typography.bodyMedium, color = gray)
                            if (d.cloudSynced) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Default.CloudDone, "已传到网盘", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            if (selecting) Checkbox(checked = selected, onCheckedChange = { actions.toggle(d) })
            else {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (busy) MaterialTheme.colorScheme.outlineVariant else WeChatGreen)
                        .clickable(enabled = !busy) { actions.wechat(d) }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) { Text("发微信", color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold) }
                IconButton(onClick = { actions.menu(d) }) { Icon(Icons.Default.MoreVert, "更多", tint = MaterialTheme.colorScheme.outline) }
            }
        }
    }
}

@Composable
fun DocGridCell(d: DocumentWithInfo, organizing: Boolean, selected: Boolean, selecting: Boolean, actions: DocActions) {
    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = { if (selecting) actions.toggle(d) else actions.open(d) },
                onLongClick = { actions.menu(d) }
            )
    ) {
        Box {
            Thumb(d, d.processingCount > 0, Modifier.fillMaxWidth().aspectRatio(0.76f))
            if (selecting) Checkbox(checked = selected, onCheckedChange = { actions.toggle(d) }, modifier = Modifier.align(Alignment.TopEnd))
            Surface(color = Color.Black.copy(alpha = 0.5f), shape = RoundedCornerShape(topStart = 8.dp), modifier = Modifier.align(Alignment.BottomEnd)) {
                Text("${d.pageCount} 页", color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(shortTitle(d.doc.title, 10), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            if (organizing) "正在识别标题…" else formatDocTime(d.doc.updatedAt).substring(5),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(bottom = 4.dp)
        )
    }
}
