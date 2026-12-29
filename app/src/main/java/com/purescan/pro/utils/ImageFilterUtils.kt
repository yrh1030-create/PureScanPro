package com.purescan.pro.utils

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

/** 页面滤镜类型 */
enum class FilterType(val label: String, val desc: String) {
    ORIGINAL("原图", "拍的什么样就什么样"),
    RED_STAMP("白底清晰（推荐）", "白纸黑字、去掉阴影，红章和签字都保留"),
    BW("黑白", "只有黑和白，打印最省墨"),
    ENHANCE("彩色照片", "保留原来的颜色，适合彩图、现场照片"),
    GRAY("灰色", "没有颜色，保留深浅");

    companion object {
        fun of(name: String?): FilterType = entries.firstOrNull { it.name == name } ?: ORIGINAL
    }
}

/**
 * 图像增强滤镜 + 仿真扫描件效果生成器。
 */
object ImageFilterUtils {

    /** 应用滤镜，返回新位图（ORIGINAL 返回 src 本身） */
    fun apply(src: Bitmap, type: FilterType, trimEdges: Boolean = true): Bitmap = when (type) {
        FilterType.ORIGINAL -> src
        FilterType.RED_STAMP -> redStamp(src, trimEdges)
        FilterType.BW -> blackWhite(src, trimEdges)
        FilterType.ENHANCE -> enhanceOriginal(src)
        FilterType.GRAY -> grayscale(src)
    }

    /** 高清去底留红章：白底黑字，去阴影、清边，保留红章和签字，见 [DocumentCleaner] */
    fun redStamp(src: Bitmap, trimEdges: Boolean = true): Bitmap = cleaned(src, DocumentCleaner.Mode.COLOR, trimEdges)

    /** 黑白省墨：同样去阴影、清边，只留纯黑纯白 */
    fun blackWhite(src: Bitmap, trimEdges: Boolean = true): Bitmap = cleaned(src, DocumentCleaner.Mode.BW, trimEdges)

    private fun cleaned(src: Bitmap, mode: DocumentCleaner.Mode, trimEdges: Boolean): Bitmap {
        val r = DocumentCleaner.clean(PageFlattener.Image(PixelOps.pixelsOf(src), src.width, src.height), mode, trimEdges)
        return PixelOps.bitmapOf(r.px, r.w, r.h)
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

    data class ScanSimOptions(val seed: Long)

    /**
     * 像好的扫描仪扫出来的：纸是干净的纯白、端端正正，只有墨迹带一点点深浅不匀，不像电脑直接画的那样死黑。
     * 不加灰底、不歪、不加边缘阴影——那些只会让页面显得脏。
     */
    fun simulateScan(src: Bitmap, opt: ScanSimOptions): Bitmap {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        var seed = (opt.seed * 7919L + 17L).toInt() or 1
        for (i in px.indices) {
            // xorshift 伪随机，速度远快于 Random
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val c = px[i]
            val dark = 255 - PixelOps.lumOf(c)
            if (dark < 6) continue
            // 越黑的地方变化越多：纯黑变成 10～26 的深灰，浅色底纹几乎不动
            val d = (18 + seed % 9) * dark / 255
            px[i] = PixelOps.argb(
                PixelOps.clamp(PixelOps.red(c) + d), PixelOps.clamp(PixelOps.green(c) + d), PixelOps.clamp(PixelOps.blue(c) + d)
            )
        }
        return PixelOps.bitmapOf(px, w, h)
    }
}
