package com.purescan.pro.utils

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 零依赖像素运算库（纯 Kotlin）。所有滤镜 / 增强 / 去手写算法都构建在这里之上。
 * 约定：pixels 为 ARGB_8888 的 IntArray，单通道数据为 0..255 的 IntArray。
 */
object PixelOps {

    @Suppress("NOTHING_TO_INLINE")
    inline fun red(c: Int) = (c shr 16) and 0xFF

    @Suppress("NOTHING_TO_INLINE")
    inline fun green(c: Int) = (c shr 8) and 0xFF

    @Suppress("NOTHING_TO_INLINE")
    inline fun blue(c: Int) = c and 0xFF

    @Suppress("NOTHING_TO_INLINE")
    inline fun clamp(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v

    @Suppress("NOTHING_TO_INLINE")
    inline fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Suppress("NOTHING_TO_INLINE")
    inline fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Suppress("NOTHING_TO_INLINE")
    inline fun lumOf(c: Int) = (77 * red(c) + 150 * green(c) + 29 * blue(c)) shr 8

    /** 几件互不相关的事同时做 */
    fun parallelTasks(vararg tasks: () -> Unit) {
        val error = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        tasks.map { t -> Thread { try { t() } catch (e: Throwable) { error.set(e) } }.apply { start() } }.forEach { it.join() }
        error.get()?.let { throw it }
    }

    /** 按行分给多个线程处理；body 只能写自己那一行的数据 */
    fun parallelRows(h: Int, step: Int = 32, body: (Int) -> Unit) {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        if (threads == 1 || h < step * 2) { for (y in 0 until h) body(y); return }
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val error = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val workers = List(threads) {
            Thread {
                try {
                    while (error.get() == null) {
                        val a = next.getAndAdd(step)
                        if (a >= h) break
                        for (y in a until minOf(h, a + step)) body(y)
                    }
                } catch (e: Throwable) {
                    error.set(e)
                }
            }.apply { start() }
        }
        workers.forEach { it.join() }
        error.get()?.let { throw it }
    }

    fun pixelsOf(b: Bitmap): IntArray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px
    }

    fun bitmapOf(px: IntArray, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    fun luminance(px: IntArray): IntArray = IntArray(px.size) { lumOf(px[it]) }

    /** 可分离均值模糊（滑动窗口，O(n)），边界钳制 */
    fun boxBlur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        if (r <= 0) return src.copyOf()
        val tmp = IntArray(w * h)
        val out = IntArray(w * h)
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = 0
            for (k in -r..r) sum += src[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / div
                val addX = min(x + r + 1, w - 1)
                val subX = max(x - r, 0)
                sum += src[row + addX] - src[row + subX]
            }
        }
        for (x in 0 until w) {
            var sum = 0
            for (k in -r..r) sum += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / div
                val addY = min(y + r + 1, h - 1)
                val subY = max(y - r, 0)
                sum += tmp[addY * w + x] - tmp[subY * w + x]
            }
        }
        return out
    }

    /** 可分离最大值滤波（仅用于小图） */
    fun maxFilter(src: IntArray, w: Int, h: Int, r: Int): IntArray = rankFilter(src, w, h, r, true)

    /** 可分离最小值滤波（仅用于小图） */
    fun minFilter(src: IntArray, w: Int, h: Int, r: Int): IntArray = rankFilter(src, w, h, r, false)

    private fun rankFilter(src: IntArray, w: Int, h: Int, r: Int, isMax: Boolean): IntArray {
        val tmp = IntArray(w * h)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var v = if (isMax) 0 else 255
                val x0 = max(0, x - r)
                val x1 = min(w - 1, x + r)
                for (k in x0..x1) {
                    val s = src[row + k]
                    if (isMax) { if (s > v) v = s } else { if (s < v) v = s }
                }
                tmp[row + x] = v
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) {
                var v = if (isMax) 0 else 255
                val y0 = max(0, y - r)
                val y1 = min(h - 1, y + r)
                for (k in y0..y1) {
                    val s = tmp[k * w + x]
                    if (isMax) { if (s > v) v = s } else { if (s < v) v = s }
                }
                out[y * w + x] = v
            }
        }
        return out
    }

    /**
     * 估计纸张背景亮度（光照场）：缩小 -> 最大值滤波抹掉文字 -> 模糊 -> 放大回原尺寸。
     * 用于去阴影、去装订中缝发黑、底色均匀洁白。返回 full-res 的单通道背景亮度。
     */
    fun estimateBackground(src: Bitmap, smallSide: Int = 256): IntArray {
        val w = src.width
        val h = src.height
        val scale = smallSide.toFloat() / max(w, h)
        val sw = max(8, (w * scale).roundToInt())
        val sh = max(8, (h * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val sp = IntArray(sw * sh)
        small.getPixels(sp, 0, sw, 0, 0, sw, sh)
        if (small !== src) small.recycle()
        // 用最大通道而非亮度：红章 / 蓝字不会被当成“暗背景”
        var lum = IntArray(sp.size) { val c = sp[it]; max(red(c), max(green(c), blue(c))) }
        val r = max(2, max(sw, sh) / 40)
        lum = maxFilter(lum, sw, sh, r)
        lum = boxBlur(lum, sw, sh, r)
        for (i in sp.indices) {
            val v = max(lum[i], 60)
            sp[i] = gray(v)
        }
        val smallBg = Bitmap.createBitmap(sp, sw, sh, Bitmap.Config.ARGB_8888)
        val big = Bitmap.createScaledBitmap(smallBg, w, h, true)
        if (big !== smallBg) smallBg.recycle()
        val bp = IntArray(w * h)
        big.getPixels(bp, 0, w, 0, 0, w, h)
        big.recycle()
        for (i in bp.indices) bp[i] = bp[i] and 0xFF
        return bp
    }

    /**
     * 光照均衡（除以背景）：把阴影区域提亮到纸白。strength 0..1。
     */
    fun normalizeIllumination(px: IntArray, bg: IntArray, strength: Float = 1f) {
        val s = strength.coerceIn(0f, 1f)
        for (i in px.indices) {
            val b = max(bg[i], 40)
            val full = 255f / b
            val f = 1f + (full - 1f) * s
            val f256 = (f * 256f).toInt()
            val c = px[i]
            val r = clamp((red(c) * f256) shr 8)
            val g = clamp((green(c) * f256) shr 8)
            val bl = clamp((blue(c) * f256) shr 8)
            px[i] = argb(r, g, bl)
        }
    }

    /** 便捷：对位图像素做光照均衡（原地修改 px） */
    fun normalize(src: Bitmap, px: IntArray, strength: Float = 1f) {
        val bg = estimateBackground(src)
        normalizeIllumination(px, bg, strength)
    }

    /**
     * CLAHE：限制对比度自适应直方图均衡（双线性插值版本）。
     */
    fun clahe(lum: IntArray, w: Int, h: Int, tilesX: Int = 8, tilesY: Int = 8, clipLimit: Float = 2f): IntArray {
        val tx = max(1, min(tilesX, w))
        val ty = max(1, min(tilesY, h))
        val tw = ceil(w / tx.toFloat()).toInt()
        val th = ceil(h / ty.toFloat()).toInt()
        val luts = Array(tx * ty) { IntArray(256) }
        val hist = IntArray(256)
        for (j in 0 until ty) for (i in 0 until tx) {
            val lut = luts[j * tx + i]
            val x0 = i * tw
            val y0 = j * th
            val x1 = min(x0 + tw, w)
            val y1 = min(y0 + th, h)
            if (x0 >= x1 || y0 >= y1) {
                for (k in 0..255) lut[k] = k
                continue
            }
            hist.fill(0)
            var count = 0
            for (y in y0 until y1) {
                val row = y * w
                for (x in x0 until x1) {
                    hist[lum[row + x]]++
                    count++
                }
            }
            val clip = max(1, (clipLimit * count / 256f).toInt())
            var excess = 0
            for (k in 0..255) if (hist[k] > clip) {
                excess += hist[k] - clip
                hist[k] = clip
            }
            val inc = excess / 256
            val rem = excess % 256
            for (k in 0..255) hist[k] += inc + if (k < rem) 1 else 0
            var cum = 0
            for (k in 0..255) {
                cum += hist[k]
                lut[k] = min(255, (cum.toLong() * 255L / max(1, count)).toInt())
            }
        }
        // 预计算列方向插值参数
        val colT0 = IntArray(w)
        val colT1 = IntArray(w)
        val colF = FloatArray(w)
        for (x in 0 until w) {
            val gx = (x - tw / 2f) / tw
            val t0 = floor(gx).toInt().coerceIn(0, tx - 1)
            colT0[x] = t0
            colT1[x] = min(t0 + 1, tx - 1)
            colF[x] = (gx - t0).coerceIn(0f, 1f)
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val gy = (y - th / 2f) / th
            val r0 = floor(gy).toInt().coerceIn(0, ty - 1)
            val r1 = min(r0 + 1, ty - 1)
            val fy = (gy - r0).coerceIn(0f, 1f)
            val row = y * w
            for (x in 0 until w) {
                val v = lum[row + x]
                val a = luts[r0 * tx + colT0[x]][v]
                val b = luts[r0 * tx + colT1[x]][v]
                val c = luts[r1 * tx + colT0[x]][v]
                val d = luts[r1 * tx + colT1[x]][v]
                val fx = colF[x]
                val top = a + (b - a) * fx
                val bottom = c + (d - c) * fx
                out[row + x] = clamp((top + (bottom - top) * fy).roundToInt())
            }
        }
        return out
    }

    /** 把亮度变化以“加性”方式回写到 RGB（保留色彩），blend 为混合比例 */
    fun applyLumDelta(px: IntArray, oldLum: IntArray, newLum: IntArray, blend: Float = 1f) {
        val b256 = (blend * 256).toInt()
        for (i in px.indices) {
            val d = ((newLum[i] - oldLum[i]) * b256) shr 8
            if (d == 0) continue
            val c = px[i]
            px[i] = argb(clamp(red(c) + d), clamp(green(c) + d), clamp(blue(c) + d))
        }
    }

    /** 二值掩码方形膨胀（可分离，滑动计数） */
    fun dilate(mask: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        if (r <= 0) return mask.copyOf()
        val tmp = BooleanArray(w * h)
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var cnt = 0
            for (k in 0..min(r, w - 1)) if (mask[row + k]) cnt++
            for (x in 0 until w) {
                tmp[row + x] = cnt > 0
                val add = x + r + 1
                val sub = x - r
                if (add < w && mask[row + add]) cnt++
                if (sub >= 0 && mask[row + sub]) cnt--
            }
        }
        for (x in 0 until w) {
            var cnt = 0
            for (k in 0..min(r, h - 1)) if (tmp[k * w + x]) cnt++
            for (y in 0 until h) {
                out[y * w + x] = cnt > 0
                val add = y + r + 1
                val sub = y - r
                if (add < h && tmp[add * w + x]) cnt++
                if (sub >= 0 && tmp[sub * w + x]) cnt--
            }
        }
        return out
    }

    /** 亮度直方图百分位 */
    fun percentile(lum: IntArray, p: Float): Int {
        val hist = IntArray(256)
        for (v in lum) hist[v]++
        val target = (lum.size * p).toLong()
        var cum = 0L
        for (k in 0..255) {
            cum += hist[k]
            if (cum >= target) return k
        }
        return 255
    }
}
