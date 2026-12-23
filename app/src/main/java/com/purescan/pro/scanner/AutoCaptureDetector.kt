package com.purescan.pro.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.purescan.pro.utils.NPoint
import com.purescan.pro.utils.PixelOps
import com.purescan.pro.utils.Quad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 自动拍摄判断：纸张四角稳定约 1 秒就拍；拍完后画面还是同一页时不会重复拍，翻页或换纸后自动拍下一张。
 * 只在相机分析线程上调用 [feed]。
 */
class AutoCaptureDetector(
    private val stableFrames: Int = 5,
    private val maxMove: Float = 0.018f,
    private val minArea: Float = 0.18f,
    private val sameCorrelation: Float = 0.88f,
    /** 中途纸面被手挡住过（多半在翻页）：几乎一模一样才算同一页，避免漏拍格式相同的表格 */
    private val sameAfterTurn: Float = 0.93f,
) {
    enum class State { SEARCHING, HOLD, SAME_PAGE, FIRE }

    private var last: Quad? = null
    private var stable = 0
    private var lastShot: FloatArray? = null
    private var lost = 0
    private var turned = false

    fun reset() {
        last = null
        stable = 0
    }

    fun feed(frame: Bitmap, quad: Quad?): State {
        if (quad == null || area(quad) < minArea || quad.isFull(0.02f)) {
            reset()
            if (++lost >= 3) turned = true
            return State.SEARCHING
        }
        lost = 0
        val prev = last
        last = quad
        if (prev == null || move(prev, quad) > maxMove) {
            stable = 1
            return State.HOLD
        }
        stable++
        if (stable < stableFrames) return State.HOLD
        val sig = signature(frame, quad)
        val shot = lastShot
        if (shot != null && correlation(shot, sig) > (if (turned) sameAfterTurn else sameCorrelation)) return State.SAME_PAGE
        lastShot = sig
        stable = 0
        turned = false
        return State.FIRE
    }

    /** 手动按快门后也记住当前页，避免紧接着又自动拍一次 */
    fun markCaptured(frame: Bitmap, quad: Quad) {
        lastShot = signature(frame, quad)
        stable = 0
        turned = false
    }

    /** 拍摄失败或放弃这张时调用，允许同一页重新拍 */
    fun forgetLastShot() {
        lastShot = null
        stable = 0
    }

    private fun move(a: Quad, b: Quad): Float {
        var m = 0f
        for (i in 0..3) {
            m = max(m, abs(a.points[i].x - b.points[i].x))
            m = max(m, abs(a.points[i].y - b.points[i].y))
        }
        return m
    }

    private fun area(q: Quad): Float {
        val p: List<NPoint> = q.points
        var s = 0f
        for (i in 0..3) {
            val n = p[(i + 1) % 4]
            s += p[i].x * n.y - n.x * p[i].y
        }
        return abs(s) / 2f
    }

    /** 把纸面拉正成小图，去掉大面积明暗，只留文字和线条的分布 */
    private fun signature(frame: Bitmap, q: Quad): FloatArray {
        val w = SIG_W
        val h = SIG_H
        val src = FloatArray(8)
        q.points.forEachIndexed { i, p ->
            src[i * 2] = p.x * frame.width
            src[i * 2 + 1] = p.y * frame.height
        }
        // 先拉正到四倍大小再逐级缩小，减少摩尔纹带来的抖动
        val k = 4
        val dst = floatArrayOf(0f, 0f, w * k.toFloat(), 0f, w * k.toFloat(), h * k.toFloat(), 0f, h * k.toFloat())
        val m = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
        val big = Bitmap.createBitmap(w * k, h * k, Bitmap.Config.ARGB_8888)
        Canvas(big).drawBitmap(frame, m, Paint(Paint.FILTER_BITMAP_FLAG))
        val mid = Bitmap.createScaledBitmap(big, w * 2, h * 2, true)
        val small = Bitmap.createScaledBitmap(mid, w, h, true)
        val lum = PixelOps.luminance(PixelOps.pixelsOf(small))
        big.recycle()
        mid.recycle()
        small.recycle()
        for (i in lum.indices) lum[i] = lum[i] * 16
        val fine = PixelOps.boxBlur(PixelOps.boxBlur(lum, w, h, 1), w, h, 1)
        val coarse = PixelOps.boxBlur(fine, w, h, 7)
        return FloatArray(lum.size) { (fine[it] - coarse[it]).toFloat() }
    }

    /** 相似度：允许几个像素的错位（四角检测每帧都会有一点抖动），取最吻合的那次 */
    private fun correlation(a: FloatArray, b: FloatArray): Float {
        var best = -1f
        for (dy in -SHIFT..SHIFT) for (dx in -SHIFT..SHIFT) {
            var ab = 0f
            var aa = 1f
            var bb = 1f
            for (y in EDGE until SIG_H - EDGE) for (x in EDGE until SIG_W - EDGE) {
                val u = a[y * SIG_W + x]
                val v = b[(y + dy) * SIG_W + x + dx]
                ab += u * v
                aa += u * u
                bb += v * v
            }
            best = max(best, ab / sqrt(aa * bb))
        }
        return best
    }

    internal fun similarity(f1: Bitmap, q1: Quad, f2: Bitmap, q2: Quad) = correlation(signature(f1, q1), signature(f2, q2))

    private companion object {
        const val SIG_W = 72
        const val SIG_H = 96
        const val SHIFT = 2
        const val EDGE = 6
    }
}
