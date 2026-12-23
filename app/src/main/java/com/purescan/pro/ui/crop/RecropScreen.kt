package com.purescan.pro.ui.crop

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.purescan.pro.appContainer
import com.purescan.pro.ui.components.CropEditor
import com.purescan.pro.ui.components.toast
import com.purescan.pro.utils.BitmapUtils
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.Quad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RecropViewModel(app: Application, state: SavedStateHandle) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository
    val pageId: Long = state.get<Long>("pageId") ?: -1L

    class Loaded(val bitmap: ImageBitmap, val initial: Quad, val auto: Quad?, val hasRaw: Boolean)

    val loaded = MutableStateFlow<Loaded?>(null)
    val failed = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            val p = repo.getPage(pageId)
            if (p == null) {
                failed.value = true
                return@launch
            }
            val src = p.rawPath ?: p.originalPath
            val bmp = withContext(Dispatchers.Default) { BitmapUtils.decodeSampled(src, 1600) }
            if (bmp == null) {
                failed.value = true
                return@launch
            }
            val auto = withContext(Dispatchers.Default) { DocumentEdgeDetector.detect(bmp) }
            val current = if (p.rawPath != null) Quad.decode(p.cropQuad) else null
            loaded.value = Loaded(bmp.asImageBitmap(), current ?: auto ?: Quad.FULL, auto, p.rawPath != null)
        }
    }

    fun apply(q: Quad, onDone: () -> Unit) = viewModelScope.launch {
        repo.recropPage(pageId, q)
        onDone()
    }
}

/** 重新裁剪页面（基于未裁剪的原始拍摄图） */
@Composable
fun RecropScreen(nav: NavController, vm: RecropViewModel = viewModel()) {
    val ctx = LocalContext.current
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    LaunchedEffect(failed) {
        if (failed) {
            ctx.toast("页面读取失败")
            nav.popBackStack()
        }
    }
    val l = loaded
    if (l == null) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
    } else {
        CropEditor(
            bitmap = l.bitmap,
            initial = l.initial,
            autoQuad = l.auto,
            title = if (l.hasRaw) "重新裁剪（基于原始拍摄图）" else "裁剪页面",
            confirmText = "应用",
            onConfirm = { q -> vm.apply(q) { nav.popBackStack() } },
            onCancel = { nav.popBackStack() }
        )
    }
}
