package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * 分清“手机截图、电子图片、已经扫好的页面”和“相机拍的纸”。
 * 前一类本来就是平的、干净的，切边、拉平、去阴影只会把它弄歪弄花，应当原样放进来。
 */
object DigitalPicture {

    fun check(file: File): Boolean {
        try {
            val e = ExifInterface(file.path)
            // 有快门、光圈记录的一定是相机拍的
            if (e.getAttribute(ExifInterface.TAG_EXPOSURE_TIME) != null || e.getAttribute(ExifInterface.TAG_F_NUMBER) != null) return false
        } catch (_: Exception) {
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) return false
        val opt = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (max(o.outWidth, o.outHeight) / opt.inSampleSize > 3000) opt.inSampleSize *= 2
        val b = BitmapFactory.decodeFile(file.path, opt) ?: return false
        return try { check(b) } finally { b.recycle() }
    }

    /**
     * 电脑画出来的底色是分毫不差的同一个颜色，大片大片地出现；
     * 相机拍的白纸哪怕看着匀，每一小块的亮度也都不一样。
     */
    fun check(b: Bitmap): Boolean {
        val long = max(b.width, b.height) / min(b.width, b.height).toFloat()
        // 相机照片压得很狠时，白纸也会出现成片同色，最多见过 0.29；手机全屏截图比照片细长，标准可以放宽
        val need = when {
            long >= 1.85f -> 0.16f
            listOf(1f, 4 / 3f, 3 / 2f, 16 / 9f).any { kotlin.math.abs(long - it) < 0.01f } -> 0.36f
            else -> 0.31f
        }
        return plainShare(b) >= need
    }

    /** 最常见的三种底色（分毫不差、整小块同色）一共占画面的多少 */
    internal fun plainShare(b: Bitmap): Float {
        val w = b.width
        val h = b.height
        val step = max(1, min(w, h) / 900) // 小块之间可以跳着看
        val row = IntArray(w * 8)
        val seen = HashMap<Int, Int>()
        var all = 0
        var y = 0
        while (y + 8 <= h) {
            b.getPixels(row, 0, w, 0, y, w, 8)
            var x = 0
            while (x + 8 <= w) {
                all++
                val c0 = row[x]
                var lo = 255
                var hi = 0
                var i = 0
                while (i < 64) {
                    val v = PixelOps.lumOf(row[(i shr 3) * w + x + (i and 7)])
                    if (v < lo) lo = v
                    if (v > hi) hi = v
                    if (hi - lo > 2) break
                    i++
                }
                if (hi - lo <= 2) {
                    val mid = row[4 * w + x + 4]
                    if (max(kotlin.math.abs(PixelOps.red(mid) - PixelOps.red(c0)), kotlin.math.abs(PixelOps.blue(mid) - PixelOps.blue(c0))) <= 3) seen[mid and 0xFFFFFF] = (seen[mid and 0xFFFFFF] ?: 0) + 1
                }
                x += 8 * step
            }
            y += 8 * step
        }
        if (all == 0) return 0f
        return seen.values.sortedDescending().take(3).sum() / all.toFloat()
    }
}
