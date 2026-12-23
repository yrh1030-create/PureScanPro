package com.purescan.pro.cloud

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.purescan.pro.appContainer
import com.purescan.pro.data.CloudSyncEntity
import com.purescan.pro.utils.BitmapUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

/** 云同步调度：扫描完成 / 文档修改后自动排队，连上 WiFi 时由系统执行（App 退到后台、重启后都有效） */
object CloudSync {
    private const val UNIQUE_NOW = "cloud_sync_now"
    private const val UNIQUE_PERIODIC = "cloud_sync_periodic"

    private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresStorageNotLow(true)
        .build()

    /**
     * @param delaySeconds 延迟执行，给连续扫描 / 编辑留出“静默期”
     */
    fun schedule(context: Context, delaySeconds: Long = 60) {
        val s = context.appContainer.cloudSettings.state.value
        val wm = WorkManager.getInstance(context)
        if (!s.anyReady) {
            wm.cancelUniqueWork(UNIQUE_NOW)
            wm.cancelUniqueWork(UNIQUE_PERIODIC)
            return
        }
        val c = constraints(s.wifiOnly)
        val once = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setConstraints(c)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        // 正在上传时不打断，排在其后
        wm.enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, once)
        val periodic = PeriodicWorkRequestBuilder<CloudSyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(c)
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
    }

    fun observeRunning(context: Context): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UNIQUE_NOW)
            .map { list -> list.any { it.state == WorkInfo.State.RUNNING } }

    /** 构建当前启用的云端 */
    fun providers(context: Context): List<CloudProvider> {
        val cs = context.appContainer.cloudSettings
        val s = cs.state.value
        return buildList {
            if (s.quarkReady) add(QuarkProvider(s.quarkCookie) { nc -> cs.update { it.copy(quarkCookie = nc) } })
            if (s.webdavReady) add(WebDavProvider(s.webdavUrl, s.webdavUser, s.webdavPass))
        }
    }
}

/**
 * 后台上传：把有改动的文档导出为 PDF，上传到 夸克网盘 / WebDAV 的
 * “<根文件夹>/<分类>/<文档名>.pdf”。每个文档、每个云端独立记录已上传版本，只传有变化的。
 */
class CloudSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = applicationContext.appContainer
        val cs = container.cloudSettings
        val s = cs.state.value
        if (!s.anyReady) return Result.success()
        val repo = container.repository
        val dao = repo.cloudSyncDao
        val providers = CloudSync.providers(applicationContext)
        if (providers.isEmpty()) return Result.success()

        val start = System.currentTimeMillis()
        val deadline = start + 8 * 60 * 1000L // WorkManager 单次约 10 分钟上限
        var uploaded = 0
        var failed = 0
        var deferred = false
        val errors = LinkedHashSet<String>()
        val authFailed = HashSet<String>()

        val docs = repo.listAllDocuments().sortedBy { it.doc.updatedAt }
        for (d in docs) {
            if (isStopped) break
            if (System.currentTimeMillis() > deadline) {
                deferred = true
                break
            }
            if (d.pageCount == 0) continue
            val docId = d.doc.id
            val version = d.doc.updatedAt
            val pending = providers.filter { p ->
                p.id !in authFailed && (dao.get(docId, p.id)?.syncedVersion ?: -1L) < version
            }
            if (pending.isEmpty()) continue
            // 刚修改 / 仍在后台处理的文档稍后再传
            if (System.currentTimeMillis() - version < 45_000 || !repo.isDocumentReady(docId)) {
                deferred = true
                continue
            }
            val pdf = try {
                repo.exportPdfForUpload(docId, s.quality)
            } catch (e: Exception) {
                failed++
                errors += "生成 PDF 失败：${d.doc.title}"
                continue
            }
            try {
                val baseName = BitmapUtils.sanitizeFileName(d.doc.title)
                for (p in pending) {
                    val old = dao.get(docId, p.id)
                    val root = if (p.id == "quark") s.quarkFolder else s.webdavFolder
                    val dirs = buildList {
                        if (root.isNotBlank()) add(root.trim())
                        if (s.groupByCategory && d.doc.category.isNotBlank()) add(d.doc.category)
                    }
                    // 其他文档已经占用了这个云端文件名：加编号，避免互相覆盖
                    val taken = dao.listFor(p.id).any { it.documentId != docId && it.remoteName == (dirs + "$baseName.pdf").joinToString("/") }
                    val fileName = if (taken) "$baseName #$docId.pdf" else "$baseName.pdf"
                    try {
                        val ref = p.upload(pdf, dirs, fileName, old?.remoteRef, old?.remoteName)
                        dao.upsert(
                            CloudSyncEntity(docId, p.id, version, ref, (dirs + fileName).joinToString("/"), null, System.currentTimeMillis())
                        )
                        uploaded++
                    } catch (e: Exception) {
                        Log.w("CloudSync", "${p.label} 上传失败：${d.doc.title}", e)
                        failed++
                        if (e is CloudException && e.authError) authFailed += p.id
                        val msg = "${p.label}：${e.message ?: e.javaClass.simpleName}"
                        errors += msg
                        dao.upsert(
                            old?.copy(lastError = msg, updatedAt = System.currentTimeMillis())
                                ?: CloudSyncEntity(docId, p.id, -1L, null, null, msg, System.currentTimeMillis())
                        )
                    }
                }
            } finally {
                pdf.delete()
            }
        }

        val summary = buildString {
            if (uploaded == 0 && failed == 0) append("没有需要上传的文档") else append("已上传 $uploaded 个")
            if (failed > 0) append("，失败 $failed 个")
            if (deferred) append("，部分文档稍后上传")
            if ("quark" in authFailed) append("。夸克登录已失效，请重新登录")
            else if (errors.isNotEmpty()) append("。").append(errors.first())
        }
        cs.update { it.copy(lastRunAt = System.currentTimeMillis(), lastMessage = summary) }

        if (deferred) CloudSync.schedule(applicationContext, 90)
        return if (failed > 0 && uploaded == 0 && authFailed.isEmpty() && runAttemptCount < 5) Result.retry() else Result.success()
    }
}
