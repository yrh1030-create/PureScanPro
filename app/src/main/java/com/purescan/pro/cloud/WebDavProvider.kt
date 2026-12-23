package com.purescan.pro.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder

/**
 * 标准 WebDAV（坚果云 / 群晖 / NAS / Nextcloud / Alist 等）。
 * 也可以通过 Alist 把夸克网盘挂载成 WebDAV 后用本方式上传（官方协议，最稳定）。
 */
class WebDavProvider(
    baseUrl: String,
    private val user: String,
    private val pass: String,
) : CloudProvider {

    override val id = "webdav"
    override val label = "WebDAV"

    private val base = baseUrl.trim().let { if (it.endsWith("/")) it else "$it/" }

    private fun auth(b: Request.Builder): Request.Builder =
        if (user.isNotEmpty()) b.header("Authorization", Credentials.basic(user, pass, Charsets.UTF_8)) else b

    private fun enc(seg: String) = URLEncoder.encode(seg, "UTF-8").replace("+", "%20")

    private fun urlOf(segments: List<String>, isDir: Boolean): String =
        base + segments.filter { it.isNotBlank() }.joinToString("/") { enc(it) } + if (isDir && segments.isNotEmpty()) "/" else ""

    private fun execute(req: Request): Int = Http.client.newCall(req).execute().use { resp ->
        if (resp.code == 401 || resp.code == 403) throw CloudException("WebDAV 认证失败（${resp.code}），请检查账号和密码 / 应用密码", authError = true)
        resp.code
    }

    private fun mkcols(dirs: List<String>) {
        val acc = ArrayList<String>()
        for (d in dirs.filter { it.isNotBlank() }) {
            acc += d
            val code = execute(auth(Request.Builder().url(urlOf(acc, true)).method("MKCOL", null)).build())
            // 201 新建；405 / 301 / 200 已存在
            if (code !in listOf(200, 201, 204, 301, 405)) throw CloudException("创建目录失败：$d（HTTP $code）")
        }
    }

    private fun exists(url: String): Boolean = execute(auth(Request.Builder().url(url).head()).build()) in 200..299

    override suspend fun upload(local: File, dirs: List<String>, fileName: String, oldRef: String?, oldName: String?): String =
        withContext(Dispatchers.IO) {
            mkcols(dirs)
            val dirPath = dirs.filter { it.isNotBlank() }
            var path = dirPath + fileName
            if (oldRef != null && oldName == path.joinToString("/")) {
                path = oldRef.split("/") // 同一份文档的新版本：覆盖原来那个文件
            } else {
                // 云端已有同名文件但不是这份文档传的：换个名字，不覆盖
                val stem = fileName.removeSuffix(".pdf")
                var k = 2
                while (k < 50 && exists(urlOf(path, false))) path = dirPath + "$stem (${k++}).pdf"
            }
            val url = urlOf(path, false)
            val body = local.asRequestBody("application/pdf".toMediaType())
            val code = execute(auth(Request.Builder().url(url).put(body)).build())
            if (code !in 200..299) throw CloudException("上传失败（HTTP $code）")
            val ref = path.joinToString("/")
            // 改名 / 改分类后删除旧文件
            if (oldRef != null && oldRef != ref) {
                runCatching { execute(auth(Request.Builder().url(urlOf(oldRef.split("/"), false)).delete()).build()) }
            }
            ref
        }

    override suspend fun test(): String = withContext(Dispatchers.IO) {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>"
            .toRequestBody("application/xml; charset=utf-8".toMediaType())
        val code = execute(auth(Request.Builder().url(base).header("Depth", "0").method("PROPFIND", body)).build())
        if (code == 207 || code in 200..299) "连接成功" else throw CloudException("连接失败（HTTP $code），请检查服务器地址")
    }
}
