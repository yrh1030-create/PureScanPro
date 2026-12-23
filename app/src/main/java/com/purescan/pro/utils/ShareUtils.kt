package com.purescan.pro.utils

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

object ShareUtils {

    const val MIME_PDF = "application/pdf"
    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val MIME_CSV = "text/csv"
    const val MIME_JPEG = "image/jpeg"

    fun mimeOf(file: File): String = when (file.extension.lowercase()) {
        "pdf" -> MIME_PDF
        "docx" -> MIME_DOCX
        "xlsx" -> MIME_XLSX
        "csv" -> MIME_CSV
        "jpg", "jpeg" -> MIME_JPEG
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    /** 调用系统原生分享（微信 / 钉钉 / WPS / 邮件…） */
    fun shareFiles(context: Context, files: List<File>, mime: String? = null) {
        if (files.isEmpty()) return
        val uris = ArrayList(files.map { uriFor(context, it) })
        val type = mime ?: if (files.size == 1) mimeOf(files[0]) else {
            val all = files.map { mimeOf(it) }.distinct()
            if (all.size == 1) all[0] else "*/*"
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                this.type = type
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                this.type = type
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(intent, "分享到").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    const val WECHAT = "com.tencent.mm"

    /**
     * 直接打开微信的“发送给朋友”选人界面，不经过系统分享面板。
     * @return false 表示没装微信或微信拒绝，调用方应改用 [shareFiles]
     */
    fun shareToWeChat(context: Context, files: List<File>): Boolean {
        if (files.isEmpty()) return false
        val uris = ArrayList(files.map { uriFor(context, it) })
        fun intent() = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = files.map { mimeOf(it) }.distinct().singleOrNull() ?: "*/*"
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            // ClipData 才能把所有文件的读取权限一并授予微信
            clipData = android.content.ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val direct = intent().setClassName(WECHAT, "com.tencent.mm.ui.tools.ShareImgUI")
        val anyEntry = intent().setPackage(WECHAT)
        for (i in listOf(direct, anyEntry)) {
            try {
                context.startActivity(i)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    /** 另存为（SAF CreateDocument 返回的 Uri） */
    fun copyFileToUri(context: Context, file: File, uri: Uri) {
        val os = context.contentResolver.openOutputStream(uri) ?: throw IOException("无法写入目标位置")
        os.use { out -> FileInputStream(file).use { it.copyTo(out, 64 * 1024) } }
    }

    /** 保存 JPEG 到系统相册 Pictures/PureScan */
    fun saveImageToGallery(context: Context, file: File, displayName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PureScan")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                resolver.openOutputStream(uri)?.use { out -> FileInputStream(file).use { it.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "PureScan")
                dir.mkdirs()
                val dest = File(dir, displayName)
                FileInputStream(file).use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
                MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(MIME_JPEG), null)
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}
