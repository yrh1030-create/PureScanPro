package com.purescan.pro.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.purescan.pro.data.CategoryEntity
import com.purescan.pro.data.DocumentWithInfo
import com.purescan.pro.data.SortMode

/** 全部文档：搜索、分类、排序、列表 / 大图 */
@Composable
fun DocsTab(
    docs: List<DocumentWithInfo>,
    categories: List<CategoryEntity>,
    category: String?,
    query: String,
    sort: SortMode,
    grid: Boolean,
    organizing: Set<Long>,
    selected: Set<Long>,
    focusSearch: Boolean,
    actions: DocActions,
    onQuery: (String) -> Unit,
    onCategory: (String?) -> Unit,
    onManageCategories: () -> Unit,
    onSort: (SortMode) -> Unit,
    onToggleGrid: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    var sortMenu by remember { mutableStateOf(false) }
    LaunchedEffect(focusSearch) {
        if (focusSearch) {
            runCatching { focus.requestFocus() }
            onFocused()
        }
    }
    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
    ) {
        Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("全部文档", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onToggleGrid) {
                Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, if (grid) "看列表" else "看大图")
            }
            Box {
                IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "排序") }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SortMode.entries.forEach { m ->
                        DropdownMenuItem(text = { Text((if (m == sort) "✓ " else "    ") + m.label) }, onClick = { onSort(m); sortMenu = false })
                    }
                }
            }
        }
        OutlinedTextField(
            value = query, onValueChange = onQuery, singleLine = true,
            placeholder = { Text("搜文件名，也能搜里面的字") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, "清空") } },
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .focusRequester(focus)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { FilterChip(selected = category == null, onClick = { onCategory(null) }, label = { Text("全部") }) }
            items(categories, key = { it.name }) { c ->
                FilterChip(selected = category == c.name, onClick = { onCategory(if (category == c.name) null else c.name) }, label = { Text(c.name) })
            }
            item { FilterChip(selected = false, onClick = onManageCategories, label = { Text("管理分类") }, leadingIcon = { Icon(Icons.Default.Edit, null) }) }
        }
        if (docs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (query.isNotEmpty() || category != null) "没有找到" else "还没有文档", color = MaterialTheme.colorScheme.outline)
            }
        } else if (grid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp), contentPadding = PaddingValues(18.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(docs, key = { it.doc.id }) { d -> DocGridCell(d, d.doc.id in organizing, d.doc.id in selected, selected.isNotEmpty(), actions) }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 36.dp)) {
                items(docs, key = { it.doc.id }) { d ->
                    DocRow(d, d.doc.id in organizing, d.doc.id in selected, selected.isNotEmpty(), showQuick = false, actions = actions)
                }
            }
        }
    }
}
