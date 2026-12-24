package com.purescan.pro.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 位图读写工具：所有解码都走“降采样 + 限制最长边”，是防止大批量扫描 OOM 的第一道防线。
 */
object BitmapUtils {

    /** 处理/存储用的最长边（约等于 A4 240dpi） */
    const val MAX_SIDE = 2800

    fun readSize(path: String): IntArray {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        return intArrayOf(o.outWidth, o.outHeight)
    }

    fun exifDegrees(path: String): Int = try {
        when (ExifInterface(path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
        )) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }
    } catch (e: Exception) {
        0
    }

    /**
     * 降采样解码，自动应用 EXIF 方向，透明图铺白底。
     */
    fun decodeSampled(path: String, maxSide: Int = MAX_SIDE): Bitmap? {
        val f = File(path)
        if (!f.exists() || f.length() == 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longSide = max(bounds.outWidth, bounds.outHeight)
        while (longSide / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp: Bitmap = try {
            BitmapFactory.decodeFile(path, opts)
        } catch (oom: OutOfMemoryError) {
            System.gc()
            opts.inSampleSize = sample * 2
            BitmapFactory.decodeFile(path, opts)
        } ?: return null
        val deg = exifDegrees(path)
        val k = maxSide.toFloat() / max(bmp.width, bmp.height)
        if (deg == 0) {
            bmp = scaleDownTo(bmp, maxSide)
        } else {
            // 缩小和转正一次做完，少搬运一遍像素
            val m = Matrix().apply { if (k < 1f) postScale(k, k); postRotate(deg.toFloat()) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        if (bmp.hasAlpha()) bmp = flattenOnWhite(bmp)
        if (bmp.config != Bitmap.Config.ARGB_8888) {
            val c = bmp.copy(Bitmap.Config.ARGB_8888, false)
            bmp.recycle()
            bmp = c
        }
        return bmp
    }

    fun scaleDownTo(b: Bitmap, maxSide: Int): Bitmap {
        val l = max(b.width, b.height)
        if (l <= maxSide) return b
        val s = maxSide.toFloat() / l
        val r = Bitmap.createScaledBitmap(
            b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true
        )
        if (r !== b) b.recycle()
        return r
    }

    /** 返回新位图（角度为 0 时返回原图） */
    fun rotate(b: Bitmap, degrees: Int): Bitmap {
        val d = ((degrees % 360) + 360) % 360
        if (d == 0) return b
        val m = Matrix().apply { postRotate(d.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    fun rotateAndRecycle(b: Bitmap, degrees: Int): Bitmap {
        val r = rotate(b, degrees)
        if (r !== b) b.recycle()
        return r
    }

    fun flattenOnWhite(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(b, 0f, 0f, null)
        }
        b.recycle()
        out.setHasAlpha(false)
        return out
    }

    fun saveJpeg(b: Bitmap, file: File, quality: Int = 92) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }
    }

    fun copyUriToFile(context: Context, uri: Uri, dest: File): File {
        dest.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取文件：$uri")
        input.use { ins -> FileOutputStream(dest).use { ins.copyTo(it, 64 * 1024) } }
        return dest
    }

    fun displayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) c.getString(i)?.let { return it }
                    }
                }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    fun sanitizeFileName(name: String, fallback: String = "文档"): String {
        val s = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").trim().trim('.')
        return if (s.isEmpty()) fallback else s.take(80)
    }
}
