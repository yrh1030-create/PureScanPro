@file:OptIn(ExperimentalMaterial3Api::class)

package com.purescan.pro.ui.ocr

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.appContainer
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.components.PageImage
import com.purescan.pro.ui.components.toast
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class OcrViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository
    val docId: Long = state.get<Long>("docId") ?: -1L

    val pages = repo.observePages(docId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList<PageEntity>())
    /** 识别进度 (已完成, 总数)，null 表示空闲 */
    val progress = MutableStateFlow<Pair<Int, Int>?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    init {
        run(force = false)
    }

    fun run(force: Boolean) = viewModelScope.launch {
        if (progress.value != null) return@launch
        val list = repo.getPages(docId)
        val todo = if (force) list else list.filter { it.ocrJson == null }
        if (todo.isEmpty()) return@launch
        progress.value = 0 to todo.size
        try {
            todo.forEachIndexed { i, p ->
                repo.ocrPage(p.id, force = true)
                progress.value = (i + 1) to todo.size
            }
            messages.emit("认好了，共 ${todo.size} 页")
        } catch (e: Exception) {
            messages.emit("识别失败：${e.message}")
        } finally {
            progress.value = null
        }
    }

    fun save(pageId: Long, text: String) = viewModelScope.launch {
        repo.updateOcrText(pageId, text)
        messages.emit("已保存校对结果")
    }
}

/** 离线 OCR 结果：逐页查看、一键复制、手动校对修改（保存后参与首页全文搜索） */
@Composable
fun OcrScreen(nav: NavController, vm: OcrViewModel = viewModel()) {
    val ctx = LocalContext.current
    val pages by vm.pages.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.messages.collect { ctx.toast(it) } }

    fun copy(text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("OCR", text))
        ctx.toast("已复制，去粘贴吧")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                title = { Text("提取文字") },
                actions = { TextButton(onClick = { vm.run(force = true) }, enabled = progress == null) { Text("重新认") } }
            )
        },
        bottomBar = {
            Button(
                onClick = { copy(pages.mapNotNull { it.ocrText }.joinToString("\n\n")) }, enabled = progress == null && pages.any { !it.ocrText.isNullOrBlank() },
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).height(56.dp)
            ) { Text("复制全部文字", style = MaterialTheme.typography.titleMedium) }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            progress?.let { (d, t) ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("正在认字，第 $d / $t 页…", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(progress = { if (t > 0) d.toFloat() / t else 0f }, modifier = Modifier.fillMaxWidth())
                }
            }
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                    var text by remember(p.id, p.ocrText) { mutableStateOf(p.ocrText ?: "") }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(48.dp, 64.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFE9EDF3))
                                ) { PageImage(p.imagePath, p.rotationDegrees, Modifier.fillMaxSize(), sizePx = 200) }
                                Spacer(Modifier.width(10.dp))
                                Text("第 ${i + 1} 页", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { copy(text) }) { Text("复制这页") }
                                TextButton(onClick = { vm.save(p.id, text) }, enabled = text != (p.ocrText ?: "")) { Text("保存") }
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = text,
                                onValueChange = { text = it },
                                placeholder = { Text(if (p.ocrJson == null) "等一下…" else "（这页没有认出字）") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 3,
                                textStyle = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
}
