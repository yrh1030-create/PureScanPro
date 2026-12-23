package com.purescan.pro

import android.app.Application
import android.content.Context
import android.net.Uri
import com.purescan.pro.data.AppDatabase
import com.purescan.pro.data.DocumentRepository
import com.purescan.pro.data.SortMode
import com.purescan.pro.utils.FilterType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

/** 简易依赖容器（不引入 DI 框架） */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = AppSettings(app)
    val cloudSettings = com.purescan.pro.cloud.CloudSettings(app)
    val database = AppDatabase.build(app)
    val fileStore = FileStore(app)
    val repository = DocumentRepository(app, database, fileStore, settings, appScope)

    /** 从微信 / 钉钉 / 文件管理器“用其他应用打开”传入、等待用户确认导入的文件 */
    val pendingImports = MutableStateFlow<List<Uri>>(emptyList())
}

/** 本地文件目录管理 */
class FileStore(context: Context) {
    private val appContext = context.applicationContext
    val pagesDir: File = File(appContext.filesDir, "pages").apply { mkdirs() }
    val mergeDir: File = File(appContext.filesDir, "merge_tmp").apply { mkdirs() }
    val exportDir: File get() = File(appContext.cacheDir, "exports").apply { mkdirs() }
    val importRoot: File get() = File(appContext.cacheDir, "imports").apply { mkdirs() }

    fun newPageFile(prefix: String, ext: String = "jpg") = File(pagesDir, "${prefix}_${UUID.randomUUID()}.$ext")
    fun newMergeFile() = File(mergeDir, "slot_${UUID.randomUUID()}.jpg")
    fun newImportDir() = File(importRoot, "job_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}").apply { mkdirs() }
    fun exportFile(name: String) = File(exportDir, name)
}

enum class ScanEngine(val label: String, val desc: String) {
    AUTO("全自动扫描（推荐）", "自己按快门，拍完自动切边拉平、起名归类"),
    MLKIT("谷歌扫描界面", "需要 Google Play 服务，每次要自己点确认保存"),
    BUILTIN("内置相机", "与全自动相同"),
}

/** 导入 Word / Excel / PDF 时自动套用的效果 */
enum class ImportStyle(val label: String, val desc: String) {
    COLOR_SCAN("彩色扫描件", "像真的扫出来的一样，保留红章和彩色"),
    BW_SCAN("黑白扫描件", "像黑白扫描仪扫出来的，省墨"),
    PLAIN("保持原样", "只转成页面，不加扫描效果"),
}

/** 应用设置（SharedPreferences + StateFlow） */
class AppSettings(context: Context) {
    private val sp = context.getSharedPreferences("purescan_settings", Context.MODE_PRIVATE)

    private val _engine = MutableStateFlow(
        runCatching { ScanEngine.valueOf(sp.getString("engine", ScanEngine.AUTO.name)!!) }.getOrDefault(ScanEngine.AUTO)
    )
    val engine: StateFlow<ScanEngine> = _engine.asStateFlow()

    private val _autoEnhance = MutableStateFlow(sp.getBoolean("auto_enhance", true))
    val autoEnhance: StateFlow<Boolean> = _autoEnhance.asStateFlow()

    private val _autoDeskew = MutableStateFlow(sp.getBoolean("auto_deskew", true))
    val autoDeskew: StateFlow<Boolean> = _autoDeskew.asStateFlow()

    private val _defaultFilter = MutableStateFlow(FilterType.of(sp.getString("default_filter", FilterType.RED_STAMP.name)))
    val defaultFilter: StateFlow<FilterType> = _defaultFilter.asStateFlow()

    private val _gridView = MutableStateFlow(sp.getBoolean("home_grid", false))
    val gridView: StateFlow<Boolean> = _gridView.asStateFlow()

    private val _sortMode = MutableStateFlow(
        runCatching { SortMode.valueOf(sp.getString("sort_mode", SortMode.UPDATED.name)!!) }.getOrDefault(SortMode.UPDATED)
    )
    val sortMode: StateFlow<SortMode> = _sortMode.asStateFlow()

    /** 纸张对准后自动按快门；默认关，由用户自己按 */
    private val _autoShoot = MutableStateFlow(sp.getBoolean("auto_shoot_on", false))
    val autoShoot: StateFlow<Boolean> = _autoShoot.asStateFlow()

    private val _importStyle = MutableStateFlow(
        runCatching { ImportStyle.valueOf(sp.getString("import_style", ImportStyle.COLOR_SCAN.name)!!) }.getOrDefault(ImportStyle.COLOR_SCAN)
    )
    val importStyle: StateFlow<ImportStyle> = _importStyle.asStateFlow()

    fun setAutoShoot(v: Boolean) { sp.edit().putBoolean("auto_shoot_on", v).apply(); _autoShoot.value = v }
    fun setImportStyle(v: ImportStyle) { sp.edit().putString("import_style", v.name).apply(); _importStyle.value = v }
    fun setEngine(v: ScanEngine) { sp.edit().putString("engine", v.name).apply(); _engine.value = v }
    fun setAutoEnhance(v: Boolean) { sp.edit().putBoolean("auto_enhance", v).apply(); _autoEnhance.value = v }
    fun setAutoDeskew(v: Boolean) { sp.edit().putBoolean("auto_deskew", v).apply(); _autoDeskew.value = v }
    fun setDefaultFilter(v: FilterType) { sp.edit().putString("default_filter", v.name).apply(); _defaultFilter.value = v }
    fun setGridView(v: Boolean) { sp.edit().putBoolean("home_grid", v).apply(); _gridView.value = v }
    fun setSortMode(v: SortMode) { sp.edit().putString("sort_mode", v.name).apply(); _sortMode.value = v }
}
