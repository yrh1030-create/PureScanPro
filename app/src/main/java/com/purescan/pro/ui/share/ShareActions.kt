package com.purescan.pro.ui.share

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.purescan.pro.appContainer
import com.purescan.pro.ui.components.BusyDialog
import com.purescan.pro.ui.components.BusyState
import com.purescan.pro.ui.components.toast
import com.purescan.pro.utils.PdfExportUtils
import com.purescan.pro.utils.ShareUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class SendTo { WECHAT, OTHER }

/** 一键发送：点一下就生成文件并直接跳到微信 / 系统分享，中间没有任何选项 */
class ShareViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = app.appContainer.repository

    class Request(val files: List<File>, val to: SendTo)

    val busy = MutableStateFlow<BusyState?>(null)
    val request = MutableStateFlow<Request?>(null)
    val error = MutableStateFlow<String?>(null)

    private fun make(label: String, to: SendTo, block: suspend ((Int, Int) -> Unit) -> List<File>) {
        if (busy.value != null) return
        busy.value = BusyState(label)
        viewModelScope.launch {
            try {
                val files = block { d, t -> busy.value = BusyState("$label $d/$t", if (t > 0) d.toFloat() / t else null) }
                request.value = Request(files, to)
            } catch (e: Exception) {
                error.value = "没有成功：${e.message}"
            } finally {
                busy.value = null
            }
        }
    }

    fun pdf(ids: List<Long>, to: SendTo) = make("正在生成 PDF", to) { p ->
        ids.map { repo.exportPdf(it, PdfExportUtils.Options(), p) }
    }

    fun word(id: Long, to: SendTo) = make("正在转成 Word", to) { p -> listOf(repo.exportWordText(id, p)) }
    fun excel(id: Long, to: SendTo) = make("正在转成 Excel", to) { p -> listOf(repo.exportExcel(id, p).first) }
    fun images(id: Long, to: SendTo) = make("正在准备图片", to) { p -> repo.exportImages(id, p) }

    fun saveToAlbum(id: Long) = make("正在存到相册", SendTo.OTHER) { p ->
        val n = repo.saveImagesToGallery(id, p)
        error.value = if (n > 0) "已存到手机相册（$n 张）" else "没有存成功，请检查存储权限"
        emptyList()
    }
}

@Composable
fun rememberShareActions(vm: ShareViewModel = viewModel()): ShareViewModel {
    val ctx = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val req by vm.request.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    LaunchedEffect(req) {
        val r = req ?: return@LaunchedEffect
        vm.request.value = null
        if (r.files.isEmpty()) return@LaunchedEffect
        if (r.to == SendTo.WECHAT && ShareUtils.shareToWeChat(ctx, r.files)) return@LaunchedEffect
        if (r.to == SendTo.WECHAT) ctx.toast("没有找到微信，请选择其他方式")
        ShareUtils.shareFiles(ctx, r.files)
    }
    LaunchedEffect(err) {
        err?.let { ctx.toast(it) }
        vm.error.value = null
    }
    busy?.let { BusyDialog(it) }
    return vm
}
