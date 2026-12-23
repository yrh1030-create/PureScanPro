package com.purescan.pro.cloud

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 夸克网盘上传（⚠ 非官方接口）。
 *
 * 夸克没有面向第三方应用的公开上传 API，这里复用夸克网页版（pan.quark.cn）使用的接口：
 * 登录凭证来自用户在 App 内 WebView 登录夸克网页版后的 Cookie。
 * 接口可能随夸克升级而失效，失效时会提示重新登录或改用 WebDAV。
 *
 * 上传流程：upload/pre -> update/hash（秒传）-> 分片 upload/auth + PUT 到 OSS -> 合并 -> upload/finish
 */
class QuarkProvider(
    private var cookie: String,
    /** Cookie 被服务端刷新时回调保存 */
    private val onCookieUpdated: (String) -> Unit,
) : CloudProvider {

    override val id = "quark"
    override val label = "夸克网盘"

    private val api = "https://drive.quark.cn/1/clouddrive"
    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"
    private val ossUa = "aliyun-sdk-js/6.6.1 Chrome 98.0.4758.80 on Windows 10 64-bit"
    private val jsonType = "application/json;charset=UTF-8".toMediaType()

    /** 目录路径 -> fid 缓存（一次同步任务内有效） */
    private val dirCache = HashMap<String, String>()

    // ------------------------------------------------------------------
    // 基础请求
    // ------------------------------------------------------------------

    private fun updateCookie(resp: Response) {
        val setCookies = resp.headers("Set-Cookie")
        if (setCookies.isEmpty()) return
        val map = LinkedHashMap<String, String>()
        cookie.split(";").map { it.trim() }.filter { it.contains('=') }.forEach {
            map[it.substringBefore('=')] = it.substringAfter('=')
        }
        var changed = false
        for (sc in setCookies) {
            val kv = sc.substringBefore(';')
            val k = kv.substringBefore('=').trim()
            val v = kv.substringAfter('=', "")
            if ((k == "__puus" || k == "__pus") && v.isNotEmpty() && map[k] != v) {
                map[k] = v
                changed = true
            }
        }
        if (changed) {
            cookie = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
            onCookieUpdated(cookie)
        }
    }

    private fun call(method: String, path: String, query: Map<String, String> = emptyMap(), body: JSONObject? = null): JSONObject {
        val url = "$api$path".toHttpUrl().newBuilder().apply {
            addQueryParameter("pr", "ucpro")
            addQueryParameter("fr", "pc")
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val rb = Request.Builder().url(url)
            .header("Cookie", cookie)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", "https://pan.quark.cn")
            .header("User-Agent", ua)
        if (method == "POST") rb.post((body ?: JSONObject()).toString().toRequestBody(jsonType)) else rb.get()
        Http.client.newCall(rb.build()).execute().use { resp ->
            updateCookie(resp)
            val text = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
                ?: throw CloudException("夸克接口返回异常（HTTP ${resp.code}）")
            val status = json.optInt("status", resp.code)
            val code = json.optInt("code", 0)
            if (resp.code == 401 || status == 401 || code == 31001) {
                throw CloudException("夸克登录已失效，请重新登录", authError = true)
            }
            if (status >= 400 || code != 0) {
                throw CloudException("夸克接口错误：${json.optString("message", "code=$code")}")
            }
            return json
        }
    }

    // ------------------------------------------------------------------
    // 目录
    // ------------------------------------------------------------------

    private fun listDir(pdirFid: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        while (page <= 50) {
            val json = call(
                "GET", "/file/sort",
                mapOf("pdir_fid" to pdirFid, "_page" to "$page", "_size" to "100", "_fetch_total" to "1", "_sort" to "file_type:asc,updated_at:desc")
            )
            val list = json.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
            for (i in 0 until list.length()) out += list.getJSONObject(i)
            val total = json.optJSONObject("metadata")?.optInt("_total", out.size) ?: out.size
            if (list.length() == 0 || out.size >= total) break
            page++
        }
        return out
    }

    private fun isDir(o: JSONObject): Boolean = o.optBoolean("dir", false) || (o.has("file") && !o.optBoolean("file", true))

    private fun ensureDir(dirs: List<String>): String {
        var parent = "0"
        val acc = StringBuilder()
        for (name in dirs.filter { it.isNotBlank() }) {
            acc.append('/').append(name)
            val key = acc.toString()
            val cached = dirCache[key]
            if (cached != null) {
                parent = cached
                continue
            }
            val existing = listDir(parent).firstOrNull { isDir(it) && it.optString("file_name") == name }
            val fid = existing?.optString("fid") ?: run {
                val r = call(
                    "POST", "/file",
                    body = JSONObject()
                        .put("pdir_fid", parent)
                        .put("file_name", name)
                        .put("dir_path", "")
                        .put("dir_init_lock", false)
                )
                r.optJSONObject("data")?.optString("fid")?.takeIf { it.isNotEmpty() }
                    ?: listDir(parent).firstOrNull { isDir(it) && it.optString("file_name") == name }?.optString("fid")
                    ?: throw CloudException("创建夸克文件夹失败：$name")
            }
            dirCache[key] = fid
            parent = fid
        }
        return parent
    }

    private fun deleteFid(fid: String) {
        call(
            "POST", "/file/delete",
            body = JSONObject()
                .put("action_type", 1)
                .put("exclude_fids", JSONArray())
                .put("filelist", JSONArray().put(fid))
        )
    }

    // ------------------------------------------------------------------
    // 上传
    // ------------------------------------------------------------------

    private fun hashes(f: File): Pair<String, String> {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        FileInputStream(f).use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md5.update(buf, 0, n)
                sha1.update(buf, 0, n)
            }
        }
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        return hex(md5.digest()) to hex(sha1.digest())
    }

    private fun gmtNow(): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date())

    private fun authKey(authInfo: String, taskId: String, authMeta: String): String {
        val r = call(
            "POST", "/file/upload/auth",
            body = JSONObject().put("auth_info", authInfo).put("auth_meta", authMeta).put("task_id", taskId)
        )
        return r.optJSONObject("data")?.optString("auth_key")?.takeIf { it.isNotEmpty() }
            ?: throw CloudException("夸克上传授权失败")
    }

    override suspend fun upload(local: File, dirs: List<String>, requestedName: String, oldRef: String?, oldName: String?): String =
        withContext(Dispatchers.IO) {
            val parent = ensureDir(dirs)
            // 先删旧版本（进回收站），避免同名文件被自动重命名为 “xxx(1).pdf”
            if (!oldRef.isNullOrEmpty()) runCatching { deleteFid(oldRef) }
            // 目录里还有同名文件（用户自己放的，或已删除文档留下的备份）：换个名字，不动它
            val names = listDir(parent).filter { !isDir(it) && it.optString("fid") != oldRef }.map { it.optString("file_name") }.toSet()
            val stem = requestedName.removeSuffix(".pdf")
            var fileName = requestedName
            var k = 2
            while (fileName in names) fileName = "$stem (${k++}).pdf"

            val mime = "application/pdf"
            val now = System.currentTimeMillis()
            val pre = call(
                "POST", "/file/upload/pre",
                body = JSONObject()
                    .put("ccp_hash_update", true)
                    .put("dir_name", "")
                    .put("file_name", fileName)
                    .put("format_type", mime)
                    .put("l_created_at", now)
                    .put("l_updated_at", now)
                    .put("pdir_fid", parent)
                    .put("size", local.length())
            )
            val data = pre.optJSONObject("data") ?: throw CloudException("夸克 pre 接口无数据")
            val taskId = data.optString("task_id")
            val fid = data.optString("fid")
            if (data.optBoolean("finish", false)) return@withContext fid

            // 秒传
            val (md5, sha1) = hashes(local)
            val hashResp = call("POST", "/file/update/hash", body = JSONObject().put("md5", md5).put("sha1", sha1).put("task_id", taskId))
            if (hashResp.optJSONObject("data")?.optBoolean("finish", false) == true) return@withContext fid

            val authInfo = data.optString("auth_info")
            val bucket = data.optString("bucket")
            val objKey = data.optString("obj_key")
            val uploadId = data.optString("upload_id")
            val uploadHost = data.optString("upload_url").substringAfter("://").trimEnd('/')
            val ossUrl = "https://$bucket.$uploadHost/$objKey"
            var partSize = pre.optJSONObject("metadata")?.optLong("part_size", 0L) ?: 0L
            if (partSize <= 0) partSize = 4L * 1024 * 1024

            // 分片上传
            val etags = ArrayList<String>()
            RandomAccessFile(local, "r").use { raf ->
                val total = local.length()
                var offset = 0L
                var part = 1
                while (offset < total) {
                    val len = minOf(partSize, total - offset).toInt()
                    val bytes = ByteArray(len)
                    raf.seek(offset)
                    raf.readFully(bytes)
                    val time = gmtNow()
                    val meta = "PUT\n\n$mime\n$time\nx-oss-date:$time\nx-oss-user-agent:$ossUa\n/$bucket/$objKey?partNumber=$part&uploadId=$uploadId"
                    val key = authKey(authInfo, taskId, meta)
                    val req = Request.Builder()
                        .url("$ossUrl?partNumber=$part&uploadId=$uploadId")
                        .header("Authorization", key)
                        .header("Content-Type", mime)
                        .header("Referer", "https://pan.quark.cn/")
                        .header("x-oss-date", time)
                        .header("x-oss-user-agent", ossUa)
                        .put(bytes.toRequestBody(mime.toMediaType()))
                        .build()
                    Http.client.newCall(req).execute().use { resp ->
                        if (resp.code != 200) throw CloudException("夸克分片上传失败（HTTP ${resp.code}）")
                        etags += resp.header("ETag").orEmpty()
                    }
                    offset += len
                    part++
                }
            }

            // 合并分片
            val xml = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<CompleteMultipartUpload>\n")
            etags.forEachIndexed { i, e -> xml.append("<Part>\n<PartNumber>${i + 1}</PartNumber>\n<ETag>$e</ETag>\n</Part>\n") }
            xml.append("</CompleteMultipartUpload>")
            val xmlBytes = xml.toString().toByteArray(Charsets.UTF_8)
            val contentMd5 = Base64.encodeToString(MessageDigest.getInstance("MD5").digest(xmlBytes), Base64.NO_WRAP)
            val cb = data.optJSONObject("callback") ?: JSONObject()
            val callbackJson = JSONObject()
                .put("callbackUrl", cb.optString("callbackUrl"))
                .put("callbackBody", cb.optString("callbackBody"))
                .toString()
            val callbackB64 = Base64.encodeToString(callbackJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val time = gmtNow()
            val meta = "POST\n$contentMd5\napplication/xml\n$time\nx-oss-callback:$callbackB64\nx-oss-date:$time\nx-oss-user-agent:$ossUa\n/$bucket/$objKey?uploadId=$uploadId"
            val key = authKey(authInfo, taskId, meta)
            val commit = Request.Builder()
                .url("$ossUrl?uploadId=$uploadId")
                .header("Authorization", key)
                .header("Content-MD5", contentMd5)
                .header("Content-Type", "application/xml")
                .header("Referer", "https://pan.quark.cn/")
                .header("x-oss-callback", callbackB64)
                .header("x-oss-date", time)
                .header("x-oss-user-agent", ossUa)
                .post(xmlBytes.toRequestBody("application/xml".toMediaType()))
                .build()
            Http.client.newCall(commit).execute().use { resp ->
                if (resp.code != 200) throw CloudException("夸克合并分片失败（HTTP ${resp.code}）")
            }

            val fin = call("POST", "/file/upload/finish", body = JSONObject().put("obj_key", objKey).put("task_id", taskId))
            delay(800)
            fin.optJSONObject("data")?.optString("fid")?.takeIf { it.isNotEmpty() } ?: fid
        }

    override suspend fun test(): String = withContext(Dispatchers.IO) {
        listDir("0")
        // 账号昵称（获取失败不影响上传）
        val nick = runCatching {
            val req = Request.Builder().url("https://pan.quark.cn/account/info?fr=pc&platform=pc")
                .header("Cookie", cookie).header("User-Agent", ua).header("Referer", "https://pan.quark.cn").build()
            Http.client.newCall(req).execute().use { r ->
                JSONObject(r.body?.string().orEmpty()).optJSONObject("data")?.optString("nickname").orEmpty()
            }
        }.getOrDefault("")
        if (nick.isNotEmpty()) "已登录：$nick" else "连接成功"
    }

    companion object {
        /** Cookie 是否包含夸克登录态 */
        fun looksLoggedIn(cookie: String?): Boolean =
            !cookie.isNullOrBlank() && (cookie.contains("__pus=") || cookie.contains("__puus="))
    }
}
