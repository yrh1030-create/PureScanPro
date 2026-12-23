@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purescan.pro.utils.FilterType
import com.purescan.pro.utils.PdfExportUtils
import com.purescan.pro.utils.PdfPageSize
import com.purescan.pro.utils.PdfQuality

/** 滤镜作用范围 */
enum class Scope(val label: String) { CURRENT("当前页"), SELECTED("已选页面"), ALL("全册") }

@Composable
fun FilterSheet(
    initialFilter: FilterType,
    initialScanSim: Boolean,
    scopes: List<Scope>,
    defaultScope: Scope,
    selectedCount: Int,
    onApply: (FilterType, Boolean, Scope) -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by remember { mutableStateOf(initialFilter) }
    var scanSim by remember { mutableStateOf(initialScanSim) }
    var scope by remember { mutableStateOf(defaultScope) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
        ) {
            Text("滤镜", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(FilterType.entries) { f ->
                    FilterChip(selected = f == filter, onClick = { filter = f }, label = { Text(f.label) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(filter.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("仿真扫描件效果")
                    Text("纸张颗粒 + 轻微倾斜 ±0.3°~0.8° + 边缘阴影", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(checked = scanSim, onCheckedChange = { scanSim = it })
            }
            Spacer(Modifier.height(12.dp))
            Text("应用范围", style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                scopes.forEach { s ->
                    Row(
                        Modifier.selectable(selected = s == scope, onClick = { scope = s }),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = s == scope, onClick = { scope = s })
                        Text(if (s == Scope.SELECTED) "已选 $selectedCount 页" else s.label)
                        Spacer(Modifier.width(8.dp))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = { onApply(filter, scanSim, scope) }, modifier = Modifier.fillMaxWidth()) { Text("应用") }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun ExportSheet(
    pageCount: Int,
    onPdf: (PdfExportUtils.Options) -> Unit,
    onWord: (editable: Boolean) -> Unit,
    onExcel: () -> Unit,
    onSaveGallery: () -> Unit,
    onShareImages: () -> Unit,
    onDismiss: () -> Unit,
) {
    var quality by remember { mutableStateOf(PdfQuality.STANDARD) }
    var size by remember { mutableStateOf(PdfPageSize.A4) }
    var numbers by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
        ) {
            Text("导出（共 $pageCount 页）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))

            SectionTitle(Icons.Default.PictureAsPdf, "PDF")
            PdfQuality.entries.forEach { q ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = q == quality, onClick = { quality = q }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = q == quality, onClick = { quality = q })
                    Text(q.label)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PdfPageSize.entries.forEach { s ->
                    RadioButton(selected = s == size, onClick = { size = s })
                    Text(s.label)
                    Spacer(Modifier.width(8.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("页脚添加页码（第 n 页 / 共 N 页）", Modifier.weight(1f))
                Switch(checked = numbers, onCheckedChange = { numbers = it })
            }
            Button(onClick = { onPdf(PdfExportUtils.Options(quality, size, numbers)) }, modifier = Modifier.fillMaxWidth()) { Text("导出 PDF") }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            SectionTitle(Icons.Default.Description, "Word (.docx)")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { onWord(true) }, modifier = Modifier.weight(1f)) { Text("可编辑文字版") }
                OutlinedButton(onClick = { onWord(false) }, modifier = Modifier.weight(1f)) { Text("高清图文版") }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            SectionTitle(Icons.Default.TableChart, "Excel (.xlsx + .csv)")
            Text("离线 OCR 按文字坐标还原行列，适合凭证、申请表、工程量清单", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = onExcel, modifier = Modifier.fillMaxWidth()) { Text("导出 Excel 表格") }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            SectionTitle(Icons.Default.Image, "高清图片")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onSaveGallery, modifier = Modifier.weight(1f)) { Text("保存到相册") }
                OutlinedButton(onClick = onShareImages, modifier = Modifier.weight(1f)) { Text("分享图片") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}
