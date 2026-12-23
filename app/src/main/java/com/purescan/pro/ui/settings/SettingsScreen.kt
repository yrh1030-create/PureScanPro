@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.purescan.pro.BuildConfig
import com.purescan.pro.ImportStyle
import com.purescan.pro.ScanEngine
import com.purescan.pro.appContainer
import com.purescan.pro.scanner.ScannerEngineSelector
import com.purescan.pro.utils.FilterType

@Composable
fun SettingsScreen(nav: NavController) {
    val ctx = LocalContext.current
    val settings = ctx.appContainer.settings
    val engine by settings.engine.collectAsStateWithLifecycle()
    val autoEnhance by settings.autoEnhance.collectAsStateWithLifecycle()
    val autoDeskew by settings.autoDeskew.collectAsStateWithLifecycle()
    val defaultFilter by settings.defaultFilter.collectAsStateWithLifecycle()
    val autoShoot by settings.autoShoot.collectAsStateWithLifecycle()
    val importStyle by settings.importStyle.collectAsStateWithLifecycle()
    val hasGms = ScannerEngineSelector.hasGms(ctx)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("设置") }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Section("云同步")
            androidx.compose.material3.OutlinedButton(
                onClick = { nav.navigate(com.purescan.pro.ui.Routes.CLOUD) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("夸克网盘 / WebDAV 自动上传（WiFi 下）") }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Section("扫描")
            SwitchRow("自动拍", "默认关。打开后纸张对准会自己按快门", autoShoot) { settings.setAutoShoot(it) }
            listOf(ScanEngine.AUTO, ScanEngine.MLKIT).filter { it == ScanEngine.AUTO || hasGms }.forEach { e ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = engine == e, onClick = { settings.setEngine(e) })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = engine == e || (e == ScanEngine.AUTO && engine == ScanEngine.BUILTIN), onClick = { settings.setEngine(e) })
                    Column {
                        Text(e.label)
                        Text(e.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Section("画质")
            SwitchRow("AI 自动增强", "拍照 / 导入后自动检测模糊、暗淡、噪点并增强", autoEnhance) { settings.setAutoEnhance(it) }
            SwitchRow("文字行拉直", "纸拱起、折过、拍歪时，把弯的文字和表格线拉平", autoDeskew) { settings.setAutoDeskew(it) }
            Spacer(Modifier.height(8.dp))
            Text("新扫描页面默认滤镜", style = MaterialTheme.typography.labelLarge)
            FilterType.entries.forEach { f ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = defaultFilter == f, onClick = { settings.setDefaultFilter(f) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = defaultFilter == f, onClick = { settings.setDefaultFilter(f) })
                    Column {
                        Text(f.label)
                        Text(f.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Section("导入 Word / Excel / PDF 时")
            ImportStyle.entries.forEach { st ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = importStyle == st, onClick = { settings.setImportStyle(st) })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = importStyle == st, onClick = { settings.setImportStyle(st) })
                    Column {
                        Text(st.label)
                        Text(st.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Section("关于")
            Text("全能纯净扫 PureScan Pro  v${BuildConfig.VERSION_NAME}")
            Text(
                "扫描、OCR、去手写、格式转换均在手机本地完成，无广告；只有在你开启云同步后，才会把文档 PDF 上传到你自己的网盘。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
