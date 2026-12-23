package com.purescan.pro.utils

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 不平整页面的拉平（纯 Kotlin，不依赖 OpenCV，方便测试）。
 *
 * 1. [flatten]：按纸张四角做透视校正，同时把弯曲 / 折出来的四条边拉直（厚册子拱起、纸张卷曲、对折）。
 * 2. [straightenText]：再看文字行和表格横线是不是弯的，弯的话整页拉直（书脊附近最常见，也能顺带纠正倾斜）。
 */
object PageFlattener {

    /**
     * 纸张外形：四角 + 四条边相对“直边”的偏移。
     * 偏移在透视校正后的单位坐标里表示：top/bottom 是竖直方向偏移，left/right 是水平方向偏移，首尾为 0。
     */
    class Shape(
        val quad: Quad,
        val top: FloatArray? = null,
        val right: FloatArray? = null,
        val bottom: FloatArray? = null,
        val left: FloatArray? = null,
        /** 四边再向内收一点（上、右、下、左，占比）：去掉厚册子露出的下层页边和桌面黑边 */
        val inset: FloatArray = FloatArray(4),
    ) {
        val curved: Boolean get() = top != null || right != null || bottom != null || left != null

        /** 四条边里最弯的那条偏离直线多少（占页面边长的比例） */
        val bend: Float get() = listOf(top, right, bottom, left).maxOf { s -> s?.maxOf { abs(it) } ?: 0f }
    }

    class Image(val px: IntArray, val w: Int, val h: Int)

    // ------------------------------------------------------------------
    // 透视
    // ------------------------------------------------------------------

    /** 单位正方形 -> 四边形的投影变换（3x3，按行） */
    class Homography(private val m: DoubleArray) {
        fun x(u: Double, v: Double) = (m[0] * u + m[1] * v + m[2]) / (m[6] * u + m[7] * v + m[8])
        fun y(u: Double, v: Double) = (m[3] * u + m[4] * v + m[5]) / (m[6] * u + m[7] * v + m[8])

        fun inverse(): Homography {
            val a = m
            return Homography(
                doubleArrayOf(
                    a[4] * a[8] - a[5] * a[7], a[2] * a[7] - a[1] * a[8], a[1] * a[5] - a[2] * a[4],
                    a[5] * a[6] - a[3] * a[8], a[0] * a[8] - a[2] * a[6], a[2] * a[3] - a[0] * a[5],
                    a[3] * a[7] - a[4] * a[6], a[1] * a[6] - a[0] * a[7], a[0] * a[4] - a[1] * a[3],
                )
            )
        }

        companion object {
            /** 四角为像素坐标 */
            fun fromUnitSquare(q: Quad, w: Float, h: Float): Homography {
                val x0 = (q.tl.x * w).toDouble(); val y0 = (q.tl.y * h).toDouble()
                val x1 = (q.tr.x * w).toDouble(); val y1 = (q.tr.y * h).toDouble()
                val x2 = (q.br.x * w).toDouble(); val y2 = (q.br.y * h).toDouble()
                val x3 = (q.bl.x * w).toDouble(); val y3 = (q.bl.y * h).toDouble()
                val sx = x0 - x1 + x2 - x3
                val sy = y0 - y1 + y2 - y3
                val dx1 = x1 - x2; val dx2 = x3 - x2
                val dy1 = y1 - y2; val dy2 = y3 - y2
                val den = dx1 * dy2 - dx2 * dy1
                val g = if (abs(den) < 1e-9) 0.0 else (sx * dy2 - dx2 * sy) / den
                val k = if (abs(den) < 1e-9) 0.0 else (dx1 * sy - sx * dy1) / den
                return Homography(
                    doubleArrayOf(
                        x1 - x0 + g * x1, x3 - x0 + k * x3, x0,
                        y1 - y0 + g * y1, y3 - y0 + k * y3, y0,
                        g, k, 1.0,
                    )
                )
            }
        }
    }

    /**
     * 估计纸张真实宽高比（宽/高）。斜着拍时近处长、远处短，直接量边长会把纸拉扁，
     * 这里按针孔相机模型反推；接近 A4 时直接取 A4 比例。
     */
    fun estimateAspect(q: Quad, w: Int, h: Int): Float {
        fun d(a: NPoint, b: NPoint) = hypot((a.x - b.x) * w, (a.y - b.y) * h)
        val measured = (d(q.tl, q.tr) + d(q.bl, q.br)) / max(1f, d(q.tl, q.bl) + d(q.tr, q.br))
        var ratio = measured
        val u0 = w / 2.0
        val v0 = h / 2.0
        fun v3(p: NPoint) = doubleArrayOf(p.x * w - u0, p.y * h - v0, 1.0)
        fun cross(a: DoubleArray, b: DoubleArray) =
            doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        val m1 = v3(q.tl); val m2 = v3(q.tr); val m3 = v3(q.bl); val m4 = v3(q.br)
        val k2 = dot(cross(m1, m4), m3) / dot(cross(m2, m4), m3)
        val k3 = dot(cross(m1, m4), m2) / dot(cross(m3, m4), m2)
        val n2 = DoubleArray(3) { k2 * m2[it] - m1[it] }
        val n3 = DoubleArray(3) { k3 * m3[it] - m1[it] }
        if (abs(n2[2]) > 0.02 && abs(n3[2]) > 0.02) {
            val f2 = -(n2[0] * n3[0] + n2[1] * n3[1]) / (n2[2] * n3[2])
            val size = max(w, h).toDouble()
            // 手机主摄焦距大约是长边像素数的 0.6~1.4 倍，超出说明估计不可靠
            if (f2 > 0.25 * size * size && f2 < 4.0 * size * size) {
                val a = (n2[0] * n2[0] + n2[1] * n2[1]) / f2 + n2[2] * n2[2]
                val b = (n3[0] * n3[0] + n3[1] * n3[1]) / f2 + n3[2] * n3[2]
                val r = sqrt(a / b).toFloat()
                if (r / measured in 0.75f..1.33f) ratio = r
            }
        }
        val a4 = 210f / 297f
        return when {
            abs(ratio / a4 - 1f) < 0.07f -> a4
            abs(ratio * a4 - 1f) < 0.07f -> 1f / a4
            else -> ratio
        }
    }

    // ------------------------------------------------------------------
    // 第一步：按纸边拉平
    // ------------------------------------------------------------------

    private fun sample(a: FloatArray?, t: Float): Float {
        if (a == null) return 0f
        val p = t.coerceIn(0f, 1f) * (a.size - 1)
        val i = min(a.size - 2, p.toInt())
        return a[i] + (a[i + 1] - a[i]) * (p - i)
    }

    private class OutSize(val w: Int, val h: Int, val longW: Float, val longH: Float)

    private fun outSize(src: Image, q: Quad, maxSide: Int): OutSize {
        fun d(a: NPoint, b: NPoint) = hypot((a.x - b.x) * src.w, (a.y - b.y) * src.h)
        val aspect = estimateAspect(q, src.w, src.h)
        val longW = max(d(q.tl, q.tr), d(q.bl, q.br))
        val longH = max(d(q.tl, q.bl), d(q.tr, q.br))
        var outW: Float
        var outH: Float
        if (longW / longH > aspect) { outW = longW; outH = longW / aspect } else { outH = longH; outW = longH * aspect }
        val s = min(1f, maxSide / max(outW, outH))
        outW *= s
        outH *= s
        return OutSize(max(16, outW.roundToInt()), max(16, outH.roundToInt()), longW, longH)
    }

    /** 几何法：按检测到的纸边拉平 */
    fun flatten(src: Image, shape: Shape, maxSide: Int): Image {
        val hm = Homography.fromUnitSquare(shape.quad, src.w.toFloat(), src.h.toFloat())
        val size = outSize(src, shape.quad, maxSide)
        val w = size.w
        val h = size.h
        val (inT, inR, inB, inL) = shape.inset.toList()
        val focal = 0.8f * max(src.w, src.h)
        val mapU = unroll(shape.top, shape.bottom, focal / max(1f, size.longW))
        val mapV = unroll(shape.left, shape.right, focal / max(1f, size.longH))
        return remap(src, w, h) { x, y, out ->
            val u = sample(mapU, inL + (x + 0.5f) / w * (1 - inL - inR))
            val v = sample(mapV, inT + (y + 0.5f) / h * (1 - inT - inB))
            // Coons 曲面：四条边的偏移向页面内部线性衰减
            val uu = u + (1 - u) * sample(shape.left, v) + u * sample(shape.right, v)
            val vv = v + (1 - v) * sample(shape.top, u) + v * sample(shape.bottom, u)
            out[0] = hm.x(uu.toDouble(), vv.toDouble()).toFloat()
            out[1] = hm.y(uu.toDouble(), vv.toDouble()).toFloat()
        }
    }

    /**
     * 弯曲 / 折叠处间距还原。两条对边之间的宽度变化反映纸面离镜头的远近，
     * 由此算出纸面的起伏，再按“沿纸面走的距离”均匀展开，书脊附近被压扁的字会恢复正常宽度。
     * 返回 展开位置 -> 照片中位置 的对照表。
     */
    private fun unroll(near: FloatArray?, far: FloatArray?, distance: Float): FloatArray {
        val n = 128
        val size = FloatArray(n + 1) { i -> (1f - sample(near, i / n.toFloat()) + sample(far, i / n.toFloat())).coerceIn(0.7f, 1.4f) }
        val len = FloatArray(n + 1)
        for (i in 0 until n) {
            val s = (size[i] + size[i + 1]) / 2f
            val dx = 1f / n / s
            val dz = distance * (1f / size[i + 1] - 1f / size[i])
            // 坡度封顶，避免检测误差被放大
            len[i + 1] = len[i] + hypot(dx, dz.coerceIn(-dx * 1.2f, dx * 1.2f))
        }
        val out = FloatArray(n + 1)
        var k = 0
        for (i in 0..n) {
            val target = len[n] * i / n
            while (k < n - 1 && len[k + 1] < target) k++
            out[i] = (k + ((target - len[k]) / (len[k + 1] - len[k])).coerceIn(0f, 1f)) / n
        }
        return out
    }

    // ------------------------------------------------------------------
    // 模型法：任意鼓包 / 褶皱
    // ------------------------------------------------------------------

    /**
     * 用 UVDoc 给出的变形网格拉平。先按四角把纸摆正并在四周留一点桌面（模型是这样训练的，效果最好），
     * 留两种宽度各算一次取平均；网格外圈再对齐到检测出的纸边，既不留黑边也不切掉内容。
     * 模型不可用或结果明显不合理时返回 null。
     */
    fun flattenWithModel(src: Image, shape: Shape, maxSide: Int, model: UvDocModel): Image? {
        val hm = Homography.fromUnitSquare(shape.quad, src.w.toFloat(), src.h.toFloat())
        val gw = UvDocModel.GRID_W
        val gh = UvDocModel.GRID_H
        val n = gw * gh
        val small = shrink(src, max(1, max(src.w, src.h) / 1100))
        val gu = FloatArray(n)
        val gv = FloatArray(n)
        val margins = floatArrayOf(0.06f, 0.08f)
        for (m in margins) {
            val g = model.predict(modelInput(small, src, hm, m)) ?: return null
            for (i in 0 until n) {
                gu[i] += ((g[0][i] + 1f) / 2f - m) / (1 - 2 * m) / margins.size
                gv[i] += ((g[1][i] + 1f) / 2f - m) / (1 - 2 * m) / margins.size
            }
        }
        // 外圈应当正好落在纸边上：算出四边差多少，向内线性分摊
        val (inT, inR, inB, inL) = shape.inset.toList()
        val dT = FloatArray(gw) { i -> sample(shape.top, gu[i]) + inT - gv[i] }
        val dB = FloatArray(gw) { i -> val k = (gh - 1) * gw + i; 1f + sample(shape.bottom, gu[k]) - inB - gv[k] }
        val dL = FloatArray(gh) { j -> val k = j * gw; sample(shape.left, gv[k]) + inL - gu[k] }
        val dR = FloatArray(gh) { j -> val k = j * gw + gw - 1; 1f + sample(shape.right, gv[k]) - inR - gu[k] }
        // 模型找的纸边和检测到的差太远，说明它看错了
        val worst = listOf(dT, dB, dL, dR).maxOf { a -> a.maxOf { abs(it) } }
        if (worst > 0.16f) return null
        for (j in 0 until gh) for (i in 0 until gw) {
            val x = i / (gw - 1f)
            val y = j / (gh - 1f)
            gv[j * gw + i] += (1 - y) * dT[i] + y * dB[i]
            gu[j * gw + i] += (1 - x) * dL[j] + x * dR[j]
        }
        // 网格不能打折、翻面
        for (j in 0 until gh - 1) for (i in 0 until gw - 1) {
            val k = j * gw + i
            val cross = (gu[k + 1] - gu[k]) * (gv[k + gw] - gv[k]) - (gv[k + 1] - gv[k]) * (gu[k + gw] - gu[k])
            if (cross <= 0.05f / n) return null
        }
        val size = outSize(src, shape.quad, maxSide)
        // 双三次加密 8 倍后再线性插值，曲面平滑且速度快
        val f = 8
        val dw = (gw - 1) * f + 1
        val dh = (gh - 1) * f + 1
        val mx = FloatArray(dw * dh)
        val my = FloatArray(dw * dh)
        for (y in 0 until dh) for (x in 0 until dw) {
            val u = gridCubic(gu, gw, gh, x / f.toFloat(), y / f.toFloat())
            val v = gridCubic(gv, gw, gh, x / f.toFloat(), y / f.toFloat())
            mx[y * dw + x] = hm.x(u.toDouble(), v.toDouble()).toFloat()
            my[y * dw + x] = hm.y(u.toDouble(), v.toDouble()).toFloat()
        }
        return remap(src, size.w, size.h) { x, y, out ->
            val fx = (x + 0.5f) / size.w * (dw - 1)
            val fy = (y + 0.5f) / size.h * (dh - 1)
            val i = min(dw - 2, fx.toInt())
            val j = min(dh - 2, fy.toInt())
            val ax = fx - i
            val ay = fy - j
            val k = j * dw + i
            fun lerp(a: FloatArray): Float {
                val t = a[k] + (a[k + 1] - a[k]) * ax
                val b = a[k + dw] + (a[k + dw + 1] - a[k + dw]) * ax
                return t + (b - t) * ay
            }
            out[0] = lerp(mx)
            out[1] = lerp(my)
        }
    }

    private fun gridCubic(g: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val ix = min(w - 2, x.toInt())
        val iy = min(h - 2, y.toInt())
        val wx = FloatArray(4).also { weights(x - ix, it) }
        val wy = FloatArray(4).also { weights(y - iy, it) }
        // 边界外按直线外推，避免边上被压弯
        fun at(i: Int, j: Int): Float = when {
            i < 0 -> 2 * at(0, j) - at(1, j)
            i >= w -> 2 * at(w - 1, j) - at(w - 2, j)
            j < 0 -> 2 * at(i, 0) - at(i, 1)
            j >= h -> 2 * at(i, h - 1) - at(i, h - 2)
            else -> g[j * w + i]
        }
        var s = 0f
        for (j in 0..3) for (i in 0..3) s += wx[i] * wy[j] * at(ix + i - 1, iy + j - 1)
        return s
    }

    private fun shrink(img: Image, f: Int): Image {
        if (f <= 1) return img
        val w = img.w / f
        val h = img.h / f
        val out = IntArray(w * h)
        val n = f * f
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0
            var g = 0
            var b = 0
            for (j in 0 until f) for (i in 0 until f) {
                val c = img.px[(y * f + j) * img.w + x * f + i]
                r += PixelOps.red(c)
                g += PixelOps.green(c)
                b += PixelOps.blue(c)
            }
            out[y * w + x] = PixelOps.argb(r / n, g / n, b / n)
        }
        return Image(out, w, h)
    }

    /** 模型输入：纸摆正、四周留 margin 的桌面 */
    private fun modelInput(small: Image, src: Image, hm: Homography, margin: Float): FloatArray {
        val w = UvDocModel.IN_W
        val h = UvDocModel.IN_H
        val out = FloatArray(3 * w * h)
        val sx = small.w.toFloat() / src.w
        val sy = small.h.toFloat() / src.h
        for (y in 0 until h) for (x in 0 until w) {
            val u = (x / (w - 1.0) - margin) / (1 - 2 * margin)
            val v = (y / (h - 1.0) - margin) / (1 - 2 * margin)
            val fx = (hm.x(u, v).toFloat() * sx - 0.5f).coerceIn(0f, small.w - 1.001f)
            val fy = (hm.y(u, v).toFloat() * sy - 0.5f).coerceIn(0f, small.h - 1.001f)
            val i = fx.toInt()
            val j = fy.toInt()
            val ax = fx - i
            val ay = fy - j
            val k = j * small.w + i
            val c00 = small.px[k]
            val c10 = small.px[k + 1]
            val c01 = small.px[k + small.w]
            val c11 = small.px[k + small.w + 1]
            for (ch in 0..2) {
                val sft = 16 - 8 * ch
                fun p(c: Int) = ((c shr sft) and 0xFF).toFloat()
                val t = p(c00) + (p(c10) - p(c00)) * ax
                val b = p(c01) + (p(c11) - p(c01)) * ax
                out[ch * w * h + y * w + x] = (t + (b - t) * ay) / 255f
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // 第二步：按文字行拉直
    // ------------------------------------------------------------------

    private const val PX = 5 // x 方向最高次数
    private const val PY = 3 // y 方向项数（0..2 次）

    /** 归一化坐标下的位移场：dest(x, y) 取自 src(x, y + D(x, y)) */
    class Warp(private val c: DoubleArray) {
        fun at(x: Float, y: Float): Float {
            val b = DoubleArray(PX * PY)
            basis(x.toDouble(), y.toDouble(), b)
            var s = 0.0
            for (i in b.indices) s += b[i] * c[i]
            return s.toFloat()
        }
    }

    /** x、y 均为 0..1；x 方向用切比雪夫多项式 T1..T5，y 方向 1, Y, Y² */
    private fun basis(x: Double, y: Double, out: DoubleArray) {
        val t = 2 * x - 1
        val yy = 2 * y - 1
        var t0 = 1.0
        var t1 = t
        var k = 0
        for (p in 0 until PX) {
            out[k++] = t1
            out[k++] = t1 * yy
            out[k++] = t1 * yy * yy
            val n = 2 * t * t1 - t0
            t0 = t1
            t1 = n
        }
    }

    private class TextLine(val xs: FloatArray, val ys: FloatArray)

    /**
     * 文字行（含表格横线）有多不平：各行上下起伏的平均值，占页高的比例；行太少时返回 null。
     * 用来在几何法和模型法之间挑更平的那个。
     */
    fun roughness(img: Image): Float? {
        val lines = textLines(img)
        if (lines.size < 5) return null
        var s = 0.0
        var n = 0.0
        for (l in lines) {
            val m = l.ys.average()
            val rms = sqrt(l.ys.sumOf { (it - m) * (it - m) } / l.ys.size)
            // 长行更能说明问题
            val wt = (l.xs.last() - l.xs.first()).toDouble()
            s += rms * wt
            n += wt
        }
        return (s / n).toFloat()
    }

    /**
     * 估计文字行的弯曲。返回 null 表示行太少、本来就是平的，或结果不可信（此时保持原样最安全）。
     */
    fun estimateTextWarp(img: Image): Warp? {
        val lines = textLines(img)
        val h = max(8, (img.h * min(1f, 1100f / max(img.w, img.h))).roundToInt())
        if (lines.size < 5) return null
        // 行要覆盖足够的高度，否则外推不可靠
        val centers = lines.map { it.ys.average().toFloat() }
        if (centers.max() - centers.min() < 0.18f) return null

        // 迭代加权最小二乘：每行一个自由截距（通过减去行内均值消去），共用一个平滑位移场
        val n = PX * PY
        val lineW = FloatArray(lines.size) { 1f }
        var coef = DoubleArray(n)
        val b = DoubleArray(n)
        fun rms(c: DoubleArray, l: TextLine): Float {
            var mr = 0.0
            val res = DoubleArray(l.xs.size)
            for (i in l.xs.indices) {
                basis(l.xs[i].toDouble(), l.ys[i].toDouble(), b)
                var p = 0.0
                for (k in 0 until n) p += b[k] * c[k]
                res[i] = l.ys[i] - p
                mr += res[i]
            }
            mr /= res.size
            var s = 0.0
            for (v in res) s += (v - mr) * (v - mr)
            return sqrt(s / res.size).toFloat()
        }

        val zero = DoubleArray(n)
        val before = FloatArray(lines.size) { rms(zero, lines[it]) }
        repeat(6) {
            val ata = Array(n) { DoubleArray(n) }
            val atb = DoubleArray(n)
            var totalW = 0.0
            lines.forEachIndexed { li, l ->
                val m = l.xs.size
                val rows = Array(m) { DoubleArray(n) }
                val avg = DoubleArray(n)
                var ya = 0.0
                for (i in 0 until m) {
                    basis(l.xs[i].toDouble(), l.ys[i].toDouble(), rows[i])
                    for (k in 0 until n) avg[k] += rows[i][k] / m
                    ya += l.ys[i].toDouble() / m
                }
                val wt = lineW[li].toDouble()
                totalW += wt * m
                for (i in 0 until m) {
                    val y = l.ys[i] - ya
                    for (a in 0 until n) {
                        val va = rows[i][a] - avg[a]
                        atb[a] += wt * va * y
                        for (c in a until n) ata[a][c] += wt * va * (rows[i][c] - avg[c])
                    }
                }
            }
            for (a in 0 until n) {
                for (c in 0 until a) ata[a][c] = ata[c][a]
                // 高次项惩罚更重，防止页边乱翘
                val order = a / PY + 1
                val yOrder = a % PY
                ata[a][a] += totalW * 2e-5 * order * order * (1 + yOrder * yOrder * 2)
            }
            coef = solve(ata, atb) ?: return null
            val rs = FloatArray(lines.size) { rms(coef, lines[it]) }
            val med = rs.sorted()[rs.size / 2].coerceAtLeast(2e-4f)
            for (i in rs.indices) lineW[i] = if (rs[i] > med * 5) 0f else 1f / (1f + (rs[i] / (med * 2)).let { it * it })
        }

        val after = FloatArray(lines.size) { rms(coef, lines[it]) }
        val good = lines.indices.filter { lineW[it] > 0f }
        if (good.size < 5) return null
        val b0 = good.map { before[it] }.average()
        val a0 = good.map { after[it] }.average()
        // 本来就平（小于约 1 像素）或改善不明显：不动
        if (b0 * h < 0.8 || a0 > b0 * 0.7 || a0 > 0.0025 || good.size < lines.size * 0.6) return null
        val warp = Warp(coef)
        // 幅度和单调性检查，避免把页面拉花
        var maxD = 0f
        for (yi in 0..20) for (xi in 0..20) {
            val x = xi / 20f
            val y = yi / 20f
            val d0 = warp.at(x, y)
            maxD = max(maxD, abs(d0))
            val slope = 1f + (warp.at(x, y + 0.01f) - d0) / 0.01f
            if (slope < 0.55f || slope > 1.6f) return null
        }
        return if (maxD > 0.12f) null else warp
    }

    /** 横向能连成行的数量；用来判断文字是横着还是竖着 */
    fun lineCount(img: Image): Int = textLines(img).size

    /** 找出文字行和表格横线，坐标归一化到 0..1 */
    private fun textLines(img: Image): List<TextLine> {
        val scale = min(1f, 1100f / max(img.w, img.h))
        val w = max(8, (img.w * scale).roundToInt())
        val h = max(8, (img.h * scale).roundToInt())
        val lum = shrinkLuminance(img, w, h)
        // 局部阈值得到墨迹（不受阴影影响）
        val r = max(6, max(w, h) / 40)
        val mean = PixelOps.boxBlur(lum, w, h, r)
        val ink = BooleanArray(w * h) { lum[it] < mean[it] - 14 }
        // 贴着纸边的黑边不算
        val mx = w / 50
        val my = h / 60
        for (y in 0 until h) for (x in 0 until w) {
            if (x < mx || x >= w - mx || y < my || y >= h - my) ink[y * w + x] = false
        }
        // 表格竖线会把上下几行粘在一起，先去掉
        val maxRun = max(12, h / 28)
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                if (!ink[y * w + x]) { y++; continue }
                var e = y
                while (e < h && ink[e * w + x]) e++
                if (e - y > maxRun) for (k in y until e) ink[k * w + x] = false
                y = e
            }
        }
        // 只在水平方向把同一行的字连起来
        val linked = dilateH(ink, w, h, max(3, w / 90))
        val labels = IntArray(w * h)
        val comps = HandwritingRemovalUtils.labelComponents(linked, w, h, labels)

        val lines = ArrayList<TextLine>()
        val step = max(4, w / 110)
        comps.forEachIndexed { ci, c ->
            if (c.width < w * 0.14f || c.width < c.height * 2.2f) return@forEachIndexed
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            var thickSum = 0f
            var x = c.minX
            while (x + step <= c.maxX + 1) {
                var sum = 0L
                var n = 0
                var lo = Int.MAX_VALUE
                var hi = -1
                for (yy in c.minY..c.maxY) for (xx in x until x + step) {
                    val i = yy * w + xx
                    if (labels[i] == ci + 1 && ink[i]) {
                        sum += yy
                        n++
                        if (yy < lo) lo = yy
                        if (yy > hi) hi = yy
                    }
                }
                if (n >= 2) {
                    xs += x + step / 2f
                    // 上下边缘中点与重心各占一半，单个字的笔画分布影响更小
                    ys += (sum.toFloat() / n + (lo + hi) / 2f) / 2f
                    thickSum += hi - lo + 1
                }
                x += step
            }
            if (xs.size < 6) return@forEachIndexed
            // 太厚的是图片、印章或粘在一起的几行，不可靠
            if (thickSum / xs.size > h * 0.05f) return@forEachIndexed
            lines += TextLine(
                FloatArray(xs.size) { xs[it] / w },
                medianSmooth(ys).let { m -> FloatArray(m.size) { m[it] / h } }
            )
        }
        return lines
    }

    /** 文字行拉直；不需要处理时返回 null */
    fun straightenText(img: Image): Image? {
        val warp = estimateTextWarp(img) ?: return null
        // 位移场平滑，先在粗网格上算好再插值，速度快得多
        val gw = 64
        val gh = 64
        val grid = Array(gh + 1) { j -> FloatArray(gw + 1) { i -> warp.at(i / gw.toFloat(), j / gh.toFloat()) } }
        return remap(img, img.w, img.h) { x, y, out ->
            val fx = x / (img.w - 1).toFloat() * gw
            val fy = y / (img.h - 1).toFloat() * gh
            val i = min(gw - 1, fx.toInt())
            val j = min(gh - 1, fy.toInt())
            val ax = fx - i
            val ay = fy - j
            val t = grid[j][i] + (grid[j][i + 1] - grid[j][i]) * ax
            val b = grid[j + 1][i] + (grid[j + 1][i + 1] - grid[j + 1][i]) * ax
            out[0] = x.toFloat()
            // 不取最边上那几行：那里可能带一丝桌面，拉伸后会变成黑边
            out[1] = (y + (t + (b - t) * ay) * img.h).coerceIn(img.h * 0.008f, img.h * 0.992f)
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private fun shrinkLuminance(img: Image, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = (y.toLong() * img.h / h).toInt()
            val y1 = max(y0 + 1, ((y + 1).toLong() * img.h / h).toInt())
            for (x in 0 until w) {
                val x0 = (x.toLong() * img.w / w).toInt()
                val x1 = max(x0 + 1, ((x + 1).toLong() * img.w / w).toInt())
                var s = 0
                var n = 0
                for (yy in y0 until y1) for (xx in x0 until x1) {
                    s += PixelOps.lumOf(img.px[yy * img.w + xx])
                    n++
                }
                out[y * w + x] = s / n
            }
        }
        return out
    }

    private fun dilateH(mask: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var until = -1
            for (x in 0 until w) {
                if (mask[row + x]) until = x + r
                if (x <= until) out[row + x] = true
            }
            until = w
            for (x in w - 1 downTo 0) {
                if (mask[row + x]) until = x - r
                if (x >= until && until < w) out[row + x] = true
            }
        }
        return out
    }

    private fun medianSmooth(v: List<Float>): FloatArray = FloatArray(v.size) { i ->
        val a = max(0, i - 2)
        val b = min(v.size - 1, i + 2)
        val s = v.subList(a, b + 1).sorted()
        s[s.size / 2]
    }

    /** 高斯消元（列主元） */
    internal fun solve(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
        val n = bIn.size
        val a = Array(n) { aIn[it].copyOf() }
        val b = bIn.copyOf()
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[p][c])) p = r
            if (abs(a[p][c]) < 1e-12) return null
            if (p != c) {
                val t = a[p]; a[p] = a[c]; a[c] = t
                val tb = b[p]; b[p] = b[c]; b[c] = tb
            }
            for (r in c + 1 until n) {
                val f = a[r][c] / a[c][c]
                if (f == 0.0) continue
                for (k in c until n) a[r][k] -= f * a[c][k]
                b[r] -= f * b[c]
            }
        }
        for (c in n - 1 downTo 0) {
            for (k in c + 1 until n) b[c] -= a[c][k] * b[k]
            b[c] /= a[c][c]
        }
        return b
    }

    fun interface Mapping {
        /** 输出像素 (x, y) 对应的源坐标写入 out[0], out[1] */
        fun map(x: Int, y: Int, out: FloatArray)
    }

    /** 多线程反向重采样（Catmull-Rom 双三次，文字边缘比双线性清楚）；超出范围处取边缘像素 */
    fun remap(src: Image, w: Int, h: Int, mapping: Mapping): Image {
        val out = IntArray(w * h)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val rows = ceil(h / threads.toFloat()).toInt()
        val workers = (0 until threads).map { t ->
            Thread {
                val p = FloatArray(2)
                val wx = FloatArray(4)
                val wy = FloatArray(4)
                for (y in t * rows until min(h, (t + 1) * rows)) for (x in 0 until w) {
                    mapping.map(x, y, p)
                    out[y * w + x] = cubic(src, p[0], p[1], wx, wy)
                }
            }.apply { start() }
        }
        workers.forEach { it.join() }
        return Image(out, w, h)
    }

    private fun weights(t: Float, o: FloatArray) {
        val t2 = t * t
        val t3 = t2 * t
        o[0] = -0.5f * t3 + t2 - 0.5f * t
        o[1] = 1.5f * t3 - 2.5f * t2 + 1f
        o[2] = -1.5f * t3 + 2f * t2 + 0.5f * t
        o[3] = 0.5f * t3 - 0.5f * t2
    }

    private fun cubic(s: Image, fx: Float, fy: Float, wx: FloatArray, wy: FloatArray): Int {
        val x = fx.coerceIn(0f, (s.w - 1).toFloat())
        val y = fy.coerceIn(0f, (s.h - 1).toFloat())
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        weights(x - ix, wx)
        weights(y - iy, wy)
        var r = 0f
        var g = 0f
        var b = 0f
        for (j in 0..3) {
            val yy = min(s.h - 1, max(0, iy + j - 1)) * s.w
            for (i in 0..3) {
                val c = s.px[yy + min(s.w - 1, max(0, ix + i - 1))]
                val k = wx[i] * wy[j]
                r += PixelOps.red(c) * k
                g += PixelOps.green(c) * k
                b += PixelOps.blue(c) * k
            }
        }
        return PixelOps.argb(
            PixelOps.clamp((r + 0.5f).toInt()), PixelOps.clamp((g + 0.5f).toInt()), PixelOps.clamp((b + 0.5f).toInt())
        )
    }
}
