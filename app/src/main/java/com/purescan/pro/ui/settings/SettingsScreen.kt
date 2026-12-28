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
import com.purescan.pro.appContainer
import com.purescan.pro.utils.FilterType

@Composable
fun SettingsScreen(nav: NavController) {
    val settings = LocalContext.current.appContainer.settings
    val defaultFilter by settings.defaultFilter.collectAsStateWithLifecycle()
    val autoShoot by settings.autoShoot.collectAsStateWithLifecycle()
    val importStyle by settings.importStyle.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("设置") }
            )
        }
    ) { padding -> SettingsContent(defaultFilter, importStyle, autoShoot, settings::setDefaultFilter, settings::setImportStyle, settings::setAutoShoot, Modifier.padding(padding)) }
}

/** 平时用不着进来；点一下就保存 */
@Composable
fun SettingsContent(
    filter: FilterType, importStyle: ImportStyle, autoShoot: Boolean,
    onFilter: (FilterType) -> Unit, onImport: (ImportStyle) -> Unit, onAutoShoot: (Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Section("以后扫出来的样子")
        FilterType.entries.sortedBy { it == FilterType.ORIGINAL }.forEach { f -> Choice(f.label, f.desc, filter == f) { onFilter(f) } }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Section("Word、Excel、PDF 导入后的样子")
        ImportStyle.entries.forEach { st -> Choice(st.label, st.desc, importStyle == st) { onImport(st) } }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        SwitchRow("自动拍", "打开后，纸对准了会自己按快门", autoShoot, onAutoShoot)
        Spacer(Modifier.height(16.dp))
        Text("全能纯净扫 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun Choice(title: String, desc: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = on, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = on, onClick = onClick)
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(desc, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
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
