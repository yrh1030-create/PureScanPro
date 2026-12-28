package com.purescan.pro.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.purescan.pro.cloud.CloudSettings
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.ui.theme.AccentBlue
import com.purescan.pro.ui.theme.Brand
import com.purescan.pro.ui.theme.StampRed

class Tool(val label: String, val icon: ImageVector, val color: Color, val desc: String, val onClick: () -> Unit)

/** 全部功能；首页放前 3 个 + “更多功能” */
class Tools(
    images: () -> Unit, files: () -> Unit, card: () -> Unit, receipts: () -> Unit, handwriting: () -> Unit, text: () -> Unit,
) {
    val all = listOf(
        Tool("相册导入", Icons.Default.Image, AccentBlue, "手机里的照片变成扫描件", images),
        Tool("文件导入", Icons.Default.FileOpen, AccentBlue, "Word、Excel、PDF 变成扫描件", files),
        Tool("扫证件", Icons.Default.Badge, Brand, "身份证正反面拼到一张 A4", card),
        Tool("票据拼页", Icons.Default.Receipt, StampRed, "2 张或 4 张发票拼到一张 A4", receipts),
        Tool("去手写", Icons.Default.AutoFixHigh, AccentBlue, "擦掉填写的字，还原空白表", handwriting),
        Tool("提取文字", Icons.Default.TextFields, Brand, "把纸上的字复制出来", text),
    )
}

@Composable
fun BrandMark(size: Int = 34) {
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.26f).dp))
            .background(Color.White),
        contentAlignment = Alignment.Center
    ) { Icon(Icons.Default.DocumentScanner, null, Modifier.size((size * 0.66f).dp), tint = Brand) }
}

/** 首页：搜索、四个常用功能、最近文档；拍照在底部大按钮 */
@Composable
fun HomeTab(
    docs: List<DocumentWithInfo>,
    organizing: Set<Long>,
    selected: Set<Long>,
    cloud: CloudSettings.State,
    tools: Tools,
    actions: DocActions,
    onSearch: () -> Unit,
    onAllDocs: () -> Unit,
    onAllTools: () -> Unit,
    onCloud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        item(key = "header") {
            Column(Modifier.background(Brand)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BrandMark()
                    Spacer(Modifier.width(10.dp))
                    Text("全能纯净扫", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onCloud) {
                        Icon(
                            when {
                                !cloud.anyReady -> Icons.Default.CloudOff
                                else -> Icons.Default.CloudQueue
                            },
                            if (cloud.anyReady) "云同步已开" else "云同步未开", tint = Color.White, modifier = Modifier.size(26.dp)
                        )
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp)
                            .height(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(onClick = onSearch)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(10.dp))
                        Text("搜文件名，也能搜里面的字", color = MaterialTheme.colorScheme.outline)
                    }
                    val shown = tools.all.take(3) + Tool("更多功能", Icons.Default.Apps, Brand, "", onAllTools)
                    shown.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                            row.forEach { t -> ToolCell(t, Modifier.weight(1f)) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                            .background(MaterialTheme.colorScheme.surface)
                    )
                }
            }
        }
        item(key = "title") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近文档", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onAllDocs)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("查看全部", color = MaterialTheme.colorScheme.outline)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
        if (docs.isEmpty()) {
            item(key = "empty") {
                Text(
                    "还没有文档\n点下面绿色的“拍照扫描”开始",
                    color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp)
                )
            }
        }
        itemsIndexed(docs, key = { _, d -> d.doc.id }) { i, d ->
            Column {
                DocRow(d, d.doc.id in organizing, d.doc.id in selected, selected.isNotEmpty(), actions)
                if (i < docs.size - 1) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
        item(key = "space") { Spacer(Modifier.height(36.dp)) }
    }
}

@Composable
private fun ToolCell(t: Tool, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = t.onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(t.icon, null, Modifier.size(36.dp), tint = t.color)
        Spacer(Modifier.height(8.dp))
        Text(t.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

/** 更多：其余功能、网盘、设置都在这一页，不再分两处找 */
@Composable
fun MoreTab(tools: Tools, cloud: CloudSettings.State, onCloud: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
    ) {
        Text("更多功能", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(18.dp))
        tools.all.forEach { t -> BigRow(t.icon, t.color, t.label, t.desc, t.onClick) }
        HorizontalDivider(Modifier.padding(horizontal = 18.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        BigRow(
            Icons.Default.CloudSync, AccentBlue, "自动存网盘",
            if (cloud.anyReady) "已开启，连上 WiFi 自动上传" else "还没开，登录一次夸克就行", onCloud
        )
        BigRow(Icons.Default.Settings, Brand, "设置", "扫出来的效果、自动拍", onSettings)
        Text(
            "扫描和认字都在手机里完成，没有广告。只有开了网盘，才会传到你自己的网盘。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(18.dp)
        )
        Spacer(Modifier.height(36.dp))
    }
}

@Composable
private fun BigRow(icon: ImageVector, color: Color, title: String, desc: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(icon, null, Modifier.size(34.dp), tint = color)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(desc, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outlineVariant)
    }
}
