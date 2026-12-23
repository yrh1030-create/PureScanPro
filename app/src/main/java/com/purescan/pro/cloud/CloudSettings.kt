package com.purescan.pro.cloud

import android.content.Context
import com.purescan.pro.utils.PdfQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 云同步设置（应用私有存储，不参与系统备份） */
class CloudSettings(context: Context) {

    data class State(
        /** 总开关：扫描完成后自动上传 */
        val enabled: Boolean = false,
        /** 仅在 WiFi（不计流量网络）下上传 */
        val wifiOnly: Boolean = true,
        /** 按分类建子文件夹 */
        val groupByCategory: Boolean = true,
        val quality: PdfQuality = PdfQuality.STANDARD,

        val quarkEnabled: Boolean = false,
        val quarkCookie: String = "",
        val quarkFolder: String = "全能纯净扫",
        val quarkNick: String = "",

        val webdavEnabled: Boolean = false,
        val webdavUrl: String = "",
        val webdavUser: String = "",
        val webdavPass: String = "",
        val webdavFolder: String = "全能纯净扫",

        val lastRunAt: Long = 0,
        val lastMessage: String = "",
    ) {
        val quarkReady get() = quarkEnabled && quarkCookie.isNotBlank()
        val webdavReady get() = webdavEnabled && webdavUrl.isNotBlank()
        val anyReady get() = enabled && (quarkReady || webdavReady)
    }

    private val sp = context.getSharedPreferences("purescan_cloud", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun load() = State(
        enabled = sp.getBoolean("enabled", false),
        wifiOnly = sp.getBoolean("wifi_only", true),
        groupByCategory = sp.getBoolean("group_by_category", true),
        quality = runCatching { PdfQuality.valueOf(sp.getString("quality", PdfQuality.STANDARD.name)!!) }.getOrDefault(PdfQuality.STANDARD),
        quarkEnabled = sp.getBoolean("quark_enabled", false),
        quarkCookie = sp.getString("quark_cookie", "") ?: "",
        quarkFolder = sp.getString("quark_folder", "全能纯净扫") ?: "全能纯净扫",
        quarkNick = sp.getString("quark_nick", "") ?: "",
        webdavEnabled = sp.getBoolean("webdav_enabled", false),
        webdavUrl = sp.getString("webdav_url", "") ?: "",
        webdavUser = sp.getString("webdav_user", "") ?: "",
        webdavPass = sp.getString("webdav_pass", "") ?: "",
        webdavFolder = sp.getString("webdav_folder", "全能纯净扫") ?: "全能纯净扫",
        lastRunAt = sp.getLong("last_run_at", 0),
        lastMessage = sp.getString("last_message", "") ?: "",
    )

    @Synchronized
    fun update(transform: (State) -> State) {
        val s = transform(_state.value)
        sp.edit()
            .putBoolean("enabled", s.enabled)
            .putBoolean("wifi_only", s.wifiOnly)
            .putBoolean("group_by_category", s.groupByCategory)
            .putString("quality", s.quality.name)
            .putBoolean("quark_enabled", s.quarkEnabled)
            .putString("quark_cookie", s.quarkCookie)
            .putString("quark_folder", s.quarkFolder)
            .putString("quark_nick", s.quarkNick)
            .putBoolean("webdav_enabled", s.webdavEnabled)
            .putString("webdav_url", s.webdavUrl)
            .putString("webdav_user", s.webdavUser)
            .putString("webdav_pass", s.webdavPass)
            .putString("webdav_folder", s.webdavFolder)
            .putLong("last_run_at", s.lastRunAt)
            .putString("last_message", s.lastMessage)
            .apply()
        _state.value = s
    }
}
