package com.purescan.pro.utils

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * AI 画质增强（双保险设计）：
 *  1. 预留 LiteRT / ONNX Runtime 端侧超分 / 去模糊模型接口 [EnhanceModel]，注册后优先使用；
 *  2. 内置纯算法兜底：光照均衡去阴影 + 自适应降噪 + CLAHE 局部对比度 + Unsharp Masking 锐化。
 */
object AiEnhanceUtils {

    /** 画质检测报告 */
    data class QualityReport(
        /** 清晰度：|Laplacian| 的 99.5 百分位，越大越清晰 */
        val sharpness: Int,
        /** 平均亮度 0..255 */
        val brightness: Double,
        /** 噪声标准差估计（Immerkær 快速噪声估计） */
        val noiseSigma: Double,
    ) {
        val isBlurry get() = sharpness < 70
        val isDark get() = brightness < 115.0
        val isNoisy get() = noiseSigma > 5.5
        val needsEnhance get() = isBlurry || isDark || isNoisy

        fun describe(): String {
            val tags = mutableListOf<String>()
            if (isBlurry) tags += "模糊"
            if (isDark) tags += "偏暗"
            if (isNoisy) tags += "噪点多"
            return if (tags.isEmpty()) "画质良好" else "检测到：" + tags.joinToString("、")
        }
    }

    /**
     * 端侧模型接口（LiteRT / ONNX Runtime 预留）。
     * 接入方式：实现该接口（如加载 assets/enhance.tflite），在 Application 中赋值给 [externalModel]。
     */
    interface EnhanceModel {
        val name: String
        fun isAvailable(): Boolean
        /** 返回增强后的新位图；返回 null 则自动回落到内置算法 */
        fun enhance(input: Bitmap): Bitmap?
    }

    @Volatile
    var externalModel: EnhanceModel? = null

    /** 画质检测（在 ≤800px 的灰度缩略图上计算，速度很快） */
    fun analyze(src: Bitmap): QualityReport {
        val scale = min(1f, 800f / max(src.width, src.height))
        val w = max(3, (src.width * scale).roundToInt())
        val h = max(3, (src.height * scale).roundToInt())
        val small = if (scale < 1f) Bitmap.createScaledBitmap(src, w, h, true) else src
        val px = PixelOps.pixelsOf(small)
        if (small !== src) small.recycle()
        val lum = PixelOps.luminance(px)

        var sum = 0L
        for (v in lum) sum += v
        val mean = sum.toDouble() / lum.size

        val lapHist = IntArray(1021)
        var noiseSum = 0.0
        var noiseCount = 0L
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val c = lum[i]
                val n = lum[i - w]
                val s = lum[i + w]
                val e = lum[i + 1]
                val wv = lum[i - 1]
                val lap = abs(4 * c - n - s - e - wv)
                lapHist[min(lap, 1020)]++
                // Immerkær 掩模：[1 -2 1; -2 4 -2; 1 -2 1]，只在平坦区统计（排除文字边缘）
                val gx = abs(e - wv)
                val gy = abs(s - n)
                if (gx + gy < 24) {
                    val m = lum[i - w - 1] - 2 * n + lum[i - w + 1] - 2 * wv + 4 * c - 2 * e +
                        lum[i + w - 1] - 2 * s + lum[i + w + 1]
                    noiseSum += abs(m)
                    noiseCount++
                }
            }
        }
        val total = (w - 2).toLong() * (h - 2)
        val target = (total * 0.995).toLong()
        var cum = 0L
        var p995 = 0
        for (k in 0..1020) {
            cum += lapHist[k]
            if (cum >= target) { p995 = k; break }
        }
        val sigma = if (noiseCount > 0) sqrt(Math.PI / 2.0) * noiseSum / (6.0 * noiseCount) else 0.0
        return QualityReport(p995, mean, sigma)
    }

    /**
     * 一键增强。优先使用外部模型，失败则使用内置算法。返回新位图（不回收 src）。
     */
    fun enhance(src: Bitmap, report: QualityReport? = null): Bitmap {
        externalModel?.let { m ->
            if (m.isAvailable()) {
                runCatching { m.enhance(src) }.getOrNull()?.let { return it }
            }
        }
        val rep = report ?: analyze(src)
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)

        // 1) 自适应光照均衡：去阴影、提亮暗部
        PixelOps.normalize(src, px, if (rep.isDark) 1f else 0.85f)

        var lum = PixelOps.luminance(px)

        // 2) 自适应降噪（sigma 滤波：仅平滑与均值差异小的像素，保护文字边缘）
        if (rep.isNoisy) {
            val bl = PixelOps.boxBlur(lum, w, h, 1)
            val thr = (rep.noiseSigma * 2.5).roundToInt().coerceIn(6, 30)
            val den = IntArray(lum.size) { i -> if (abs(lum[i] - bl[i]) < thr) bl[i] else lum[i] }
            PixelOps.applyLumDelta(px, lum, den)
            lum = den
        }

        // 3) CLAHE 局部对比度增强（与原亮度 1:1 混合，避免过度）
        val cl = PixelOps.clahe(lum, w, h, 8, 8, if (rep.isDark) 2.5f else 1.8f)
        val mixed = IntArray(lum.size) { (lum[it] + cl[it]) shr 1 }

        // 4) Unsharp Masking 锐化（模糊图像使用更大半径与强度）
        val baseR = max(1, max(w, h) / 1400)
        val radius = if (rep.isBlurry) baseR + 1 else baseR
        val amount = if (rep.isBlurry) 1.6f else 0.8f
        var blurred = PixelOps.boxBlur(mixed, w, h, radius)
        blurred = PixelOps.boxBlur(blurred, w, h, radius)
        val sharp = IntArray(lum.size) { i ->
            PixelOps.clamp((mixed[i] + amount * (mixed[i] - blurred[i])).roundToInt())
        }
        PixelOps.applyLumDelta(px, lum, sharp)
        return PixelOps.bitmapOf(px, w, h)
    }

    /**
     * Unsharp Masking 单独入口（滤镜复用）
     */
    fun unsharp(px: IntArray, w: Int, h: Int, radius: Int, amount: Float) {
        val lum = PixelOps.luminance(px)
        var b = PixelOps.boxBlur(lum, w, h, radius)
        b = PixelOps.boxBlur(b, w, h, radius)
        val sharp = IntArray(lum.size) { i -> PixelOps.clamp((lum[i] + amount * (lum[i] - b[i])).roundToInt()) }
        PixelOps.applyLumDelta(px, lum, sharp)
    }
}
