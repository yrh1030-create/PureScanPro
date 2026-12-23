package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** 页面滤镜类型 */
enum class FilterType(val label: String, val desc: String) {
    ORIGINAL("原图", "不做处理"),
    RED_STAMP("高清去底留红章", "纯白底、去阴影、加深黑字，保留红章与签字（工程/财务推荐）"),
    BW("黑白省墨", "纯白底纯黑字，体积最小，适合黑白打印"),
    ENHANCE("原图增强", "保留原色，仅锐化与提亮（彩色图纸 / 现场照）"),
    GRAY("灰度", "保留层次感的黑白效果");

    companion object {
        fun of(name: String?): FilterType = entries.firstOrNull { it.name == name } ?: ORIGINAL
    }
}

/**
 * 图像增强滤镜 + 仿真扫描件效果生成器。
 */
object ImageFilterUtils {

    /** 应用滤镜，返回新位图（ORIGINAL 返回 src 本身） */
    fun apply(src: Bitmap, type: FilterType): Bitmap = when (type) {
        FilterType.ORIGINAL -> src
        FilterType.RED_STAMP -> redStamp(src)
        FilterType.BW -> blackWhite(src)
        FilterType.ENHANCE -> enhanceOriginal(src)
        FilterType.GRAY -> grayscale(src)
    }

    /**
     * 高清去底留红章：
     * 背景除法去阴影 -> 中性色像素走“白底黑字”曲线 -> 彩色墨迹（红章 / 蓝黑签字）保留并提饱和。
     * 也用于针式打印发票、复写联：中灰字迹会被显著加深。
     */
    fun redStamp(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 1f)
        // 预计算中性色曲线
        val curve = IntArray(256) { v ->
            when {
                v >= 208 -> 255
                v <= 70 -> (v * 0.5f).roundToInt()
                else -> {
                    val t = (v - 70) / 138f
                    (35 + t.pow(1.7f) * 220).roundToInt().coerceIn(0, 255)
                }
            }
        }
        for (i in px.indices) {
            val c = px[i]
            val r = PixelOps.red(c)
            val g = PixelOps.green(c)
            val b = PixelOps.blue(c)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val chroma = mx - mn
            val lum = (77 * r + 150 * g + 29 * b) shr 8
            val colored = (chroma >= 38 && mx >= 60) || (mx > 0 && chroma * 100 / mx >= 42 && chroma >= 22)
            if (colored && lum < 235) {
                // 保留彩色：提饱和、略加深
                val k = 1.35f
                val nr = PixelOps.clamp((lum + (r - lum) * k).roundToInt() * 94 / 100)
                val ng = PixelOps.clamp((lum + (g - lum) * k).roundToInt() * 94 / 100)
                val nb = PixelOps.clamp((lum + (b - lum) * k).roundToInt() * 94 / 100)
                px[i] = PixelOps.argb(nr, ng, nb)
            } else {
                px[i] = PixelOps.gray(curve[lum])
            }
        }
        AiEnhanceUtils.unsharp(px, w, h, max(1, max(w, h) / 1600), 0.5f)
        return PixelOps.bitmapOf(px, w, h)
    }

    /** 黑白省墨：去阴影 + 局部自适应阈值 */
    fun blackWhite(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 1f)
        val lum = PixelOps.luminance(px)
        val r = max(8, max(w, h) / 60)
        val mean = PixelOps.boxBlur(lum, w, h, r)
        for (i in px.indices) {
            val v = lum[i]
            val black = v < 95 || (v < mean[i] - 12 && v < 205)
            px[i] = if (black) PixelOps.gray(0) else PixelOps.gray(255)
        }
        return PixelOps.bitmapOf(px, w, h)
    }

    /** 原图增强：轻度去阴影 + 锐化 + 提亮 + 饱和度 */
    fun enhanceOriginal(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 0.5f)
        AiEnhanceUtils.unsharp(px, w, h, max(1, max(w, h) / 1200), 0.7f)
        for (i in px.indices) {
            val c = px[i]
            val r = PixelOps.red(c)
            val g = PixelOps.green(c)
            val b = PixelOps.blue(c)
            val l = (77 * r + 150 * g + 29 * b) shr 8
            val k = 1.15f
            px[i] = PixelOps.argb(
                PixelOps.clamp((l + (r - l) * k + 4).roundToInt()),
                PixelOps.clamp((l + (g - l) * k + 4).roundToInt()),
                PixelOps.clamp((l + (b - l) * k + 4).roundToInt())
            )
        }
        return PixelOps.bitmapOf(px, w, h)
    }

    /** 灰度：轻度去阴影 + 百分位对比度拉伸 */
    fun grayscale(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 0.8f)
        val lum = PixelOps.luminance(px)
        val lo = PixelOps.percentile(lum, 0.01f)
        val hi = max(lo + 1, PixelOps.percentile(lum, 0.97f))
        for (i in px.indices) {
            val v = PixelOps.clamp((lum[i] - lo) * 255 / (hi - lo))
            px[i] = PixelOps.gray(v)
        }
        return PixelOps.bitmapOf(px, w, h)
    }

    // ------------------------------------------------------------------
    // 仿真扫描件效果生成器
    // ------------------------------------------------------------------

    data class ScanSimOptions(
        val seed: Long,
        /** 纸张颗粒噪点强度 0..2 */
        val grain: Float = 1f,
        /** 极轻微随机倾斜 ±0.3°~0.8° */
        val tilt: Boolean = true,
        /** 轻微边缘阴影 */
        val edgeShadow: Boolean = true,
        /** 轻微对比度抖动 */
        val contrastJitter: Boolean = true,
    )

    /**
     * 给页面施加“真实扫描仪”物理特征：纸张底色、颗粒噪点、轻微对比度变化、边缘阴影、轻微倾斜。
     * 输出为普通位图（最终会以纯图像形式写入 PDF，不可编辑）。
     */
    fun simulateScan(src: Bitmap, opt: ScanSimOptions): Bitmap {
        val rnd = java.util.Random(opt.seed * 7919L + 17L)
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        val contrast = if (opt.contrastJitter) 0.93f + rnd.nextFloat() * 0.06f else 1f
        val paper = 246 - rnd.nextInt(6) // 纸张不是绝对纯白
        val grainAmp = (5f * opt.grain).roundToInt().coerceAtLeast(0)
        // 边缘阴影：随机选择左侧（装订边）或上侧
        val shadowLeft = rnd.nextBoolean()
        val shadowWidth = max(4f, (if (shadowLeft) w else h) * (0.015f + rnd.nextFloat() * 0.015f))
        val shadowDepth = 10 + rnd.nextInt(12)
        var seed = (opt.seed xor 0x5DEECE66DL).toInt() or 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = px[i]
                // xorshift 伪随机，速度远快于 Random
                seed = seed xor (seed shl 13)
                seed = seed xor (seed ushr 17)
                seed = seed xor (seed shl 5)
                val noise = if (grainAmp > 0) (seed % (grainAmp + 1)) else 0
                var shade = 0
                if (opt.edgeShadow) {
                    val d = if (shadowLeft) x.toFloat() else y.toFloat()
                    if (d < shadowWidth) shade = ((1f - d / shadowWidth) * (1f - d / shadowWidth) * shadowDepth).roundToInt()
                }
                fun tone(v: Int): Int {
                    var t = ((v - 128) * contrast + 128).roundToInt()
                    t = t * paper / 255
                    return PixelOps.clamp(t + noise - shade)
                }
                px[i] = PixelOps.argb(tone(PixelOps.red(c)), tone(PixelOps.green(c)), tone(PixelOps.blue(c)))
            }
        }
        val toned = PixelOps.bitmapOf(px, w, h)
        if (!opt.tilt) return toned
        val angle = (0.3f + rnd.nextFloat() * 0.5f) * if (rnd.nextBoolean()) 1f else -1f
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(PixelOps.gray(paper - 4))
        canvas.save()
        canvas.rotate(angle, w / 2f, h / 2f)
        canvas.drawBitmap(toned, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        canvas.restore()
        toned.recycle()
        return out
    }
}
