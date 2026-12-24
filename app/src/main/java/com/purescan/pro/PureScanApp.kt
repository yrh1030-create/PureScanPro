package com.purescan.pro

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import com.purescan.pro.cloud.CloudSync
import com.purescan.pro.utils.DocumentEdgeDetector
import com.purescan.pro.utils.OcrEngine
import com.purescan.pro.utils.UvDocModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

open class PureScanApp : Application(), ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        OcrEngine.instance = OcrEngine.fromAssets(this)
        container.appScope.launch {
            DocumentEdgeDetector.init()
            DocumentEdgeDetector.model = UvDocModel.fromAssets(this@PureScanApp)
            // 断点续扫：上次被杀进程时未处理完的页面继续处理
            container.repository.resumePendingWork()
            container.repository.cleanupTempFiles()
        }
        // 云同步：启动时补传；之后每当文档有新增 / 修改，静默 5 秒后排队上传（连上 WiFi 自动执行）
        CloudSync.schedule(this, 30)
        container.appScope.launch {
            container.repository.observeLastUpdate()
                .distinctUntilChanged()
                .drop(1)
                .debounce(5_000)
                .collect { CloudSync.schedule(this@PureScanApp, 60) }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 退到后台或内存紧张时放掉模型占用的内存
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            container.appScope.launch {
                DocumentEdgeDetector.model?.release()
                OcrEngine.instance?.release()
            }
        }
    }

    /** Coil：缩略图降采样 + 内存缓存上限，防止大文档列表 OOM */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .crossfade(true)
        .allowRgb565(true)
        .build()
}

val Context.appContainer: AppContainer
    get() = (applicationContext as PureScanApp).container
