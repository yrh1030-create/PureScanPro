package com.purescan.pro.utils

import org.opencv.core.Mat
import org.opencv.core.CvType
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 纸张外形检测：多种二值化方式各出候选轮廓，打分选最像一张纸的；
 * 再沿轮廓拟合四条（可能弯曲的）边，并把厚册子露出的下层页边收掉。
 * 输入是缩小后的 ARGB 像素，调用前必须已加载 OpenCV。
 */
internal object PageDetector {

    const val WORK_SIDE = 600

    /** 测试时用来看判断依据 */
    var trace: ((String) -> Unit)? = null

    private class Candidate(val corners: Array<Point>, val contour: Array<Point>, val score: Double)

    /** @param curves true 时额外拟合弯曲的边（拍照后处理用）；实时预览传 false 更快 */
    fun detect(px: IntArray, w: Int, h: Int, curves: Boolean): PageFlattener.Shape? {
        val lum = PixelOps.luminance(px)
        val best = findPage(px, lum, w, h) ?: return null
        val c = best.corners
        val quad = quadOf(c, w, h)
        if (!curves) return PageFlattener.Shape(quad)
        val sides = fitSides(quad, best.contour, w, h)
        val shape = PageFlattener.Shape(quad, sides[0], sides[1], sides[2], sides[3])
        return PageFlattener.Shape(quad, sides[0], sides[1], sides[2], sides[3], measureInset(shape, lum, w, h))
    }

    // ------------------------------------------------------------------
    // 摊开的装订本：左右两页分开
    // ------------------------------------------------------------------

    /** 只有一页时返回一个；摊开的两页返回两个（先左后右）；只露出一部分的那页会被丢掉 */
    fun detectPages(px: IntArray, w: Int, h: Int): List<PageFlattener.Shape> {
        val lum = PixelOps.luminance(px)
        val all = ArrayList<Candidate>()
        val best = findPage(px, lum, w, h, all) ?: return emptyList()
        val c = best.corners
        val quad = quadOf(c, w, h)
        fun shapeOf(q: Quad, contour: Array<Point> = best.contour, straight: Int = -1): PageFlattener.Shape {
            val s = fitSides(q, contour, w, h)
            if (straight >= 0) s[straight] = null // 书缝这一侧没有真实纸边
            return PageFlattener.Shape(q, s[0], s[1], s[2], s[3], measureInset(PageFlattener.Shape(q, s[0], s[1], s[2], s[3]), lum, w, h))
        }
        val aspect = PageFlattener.estimateAspect(quad, w, h)
        // 先看竖着的书缝；照片方向存错时书缝会是横的，也查一下
        for (turned in listOf(false, true)) {
            if ((if (turned) 1 / aspect else aspect) < 0.85f) continue
            val seam = findSeam(px, quad, w, h, turned) ?: continue
            val hm = PageFlattener.Homography.fromUnitSquare(quad, w.toFloat(), h.toFloat())
            val inv = hm.inverse()
            // 书缝两端落在真实纸边上（摊开时书缝处的纸边往往是凹进去的）
            fun end(far: Boolean, s: Float): NPoint {
                val at = if (far) 1.0 else 0.0
                val near = best.contour.map { val u = inv.x(it.x, it.y); val v = inv.y(it.x, it.y); if (turned) v to u else u to v }
                    .filter { abs(it.first - s) < 0.02 && abs(it.second - at) < 0.12 }.map { it.second }.sorted()
                val t = if (near.isEmpty()) at else near[near.size / 2]
                val x = if (turned) hm.x(t, s.toDouble()) else hm.x(s.toDouble(), t)
                val y = if (turned) hm.y(t, s.toDouble()) else hm.y(s.toDouble(), t)
                return NPoint((x / w).toFloat().coerceIn(0f, 1f), (y / h).toFloat().coerceIn(0f, 1f))
            }
            val a = end(false, seam.first)
            val b = end(true, seam.second)
            val halves = if (turned) listOf(Quad(quad.tl, quad.tr, b, a), Quad(a, b, quad.br, quad.bl))
            else listOf(Quad(quad.tl, a, b, quad.bl), Quad(a, quad.tr, quad.br, b))
            val mid = (seam.first + seam.second) / 2
            val sizes = listOf(mid, 1 - mid)
            // 旁边那页只露出一条：只要完整的这页
            val whole = halves.indices.filter { sizes[it] > sizes.max() * 0.6f }
            // 单面打印的合同翻开后，左边是上一页的空白背面，不要
            val inks = whole.map { inkRatio(halves[it], lum, w, h) }
            val keep = whole.filterIndexed { i, _ -> inks[i] > 0.0015f || inks[i] == inks.max() }
            return keep.map { shapeOf(halves[it]) }
        }
        // 书缝太深时会只认出其中一页：看看紧挨着的旁边是不是还有一页，免得漏掉
        val other = neighbour(best, all, w, h) ?: return listOf(shapeOf(quad))
        val sideways = abs(best.corners.sumOf { it.x } - other.corners.sumOf { it.x }) > abs(best.corners.sumOf { it.y } - other.corners.sumOf { it.y })
        val (p1, p2) = listOf(best, other).sortedBy { k -> if (sideways) k.corners.sumOf { it.x } else k.corners.sumOf { it.y } }
        val q1 = quadOf(p1.corners, w, h)
        val q2 = quadOf(p2.corners, w, h)
        // 书缝在两页之间最暗的那条线上；两页都延伸到那里，阴影里的字不丢也不切错边
        val (a1, a2) = if (sideways) q1.tr to q1.br else q1.bl to q1.br
        val (b1, b2) = if (sideways) q2.tl to q2.bl else q2.tl to q2.tr
        fun lerp(a: NPoint, b: NPoint, t: Float) = NPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        val f = (0..60).map { -0.25f + 1.5f * it / 60 }.minByOrNull { k ->
            val v = IntArray(80) { i ->
                val q = lerp(lerp(a1, b1, k), lerp(a2, b2, k), (i + 0.5f) / 80)
                val x = (q.x * w).roundToInt().coerceIn(0, w - 1)
                lum[(q.y * h).roundToInt().coerceIn(0, h - 1) * w + x]
            }
            v.sort()
            v[56] // 取较亮的分位，避免被文字干扰
        } ?: 0.5f
        // 粗线条的表格会被看成左右两块：有横线连着的是同一张纸，拼回去
        val c1 = lerp(a1, b1, f)
        val c2 = lerp(a2, b2, f)
        val across = (if (sideways) hypot((q1.tr.x - q1.tl.x) * w, (q1.tr.y - q1.tl.y) * h) else hypot((q1.bl.x - q1.tl.x) * w, (q1.bl.y - q1.tl.y) * h)) * 0.08f
        if (TableLines.isRule(lum, w, h, c1.x * w, c1.y * h, c2.x * w, c2.y * h, across)) {
            val one = if (sideways) Quad(q1.tl, q2.tr, q2.br, q1.bl) else Quad(q1.tl, q1.tr, q2.br, q2.bl)
            return listOf(PageFlattener.Shape(one))
        }
        fun mid(a: NPoint, b: NPoint) = lerp(a, b, f).let { NPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
        val parts = if (sideways) {
            val t = mid(q1.tr, q2.tl)
            val m = mid(q1.br, q2.bl)
            listOf(Triple(q1.copy(tr = t, br = m), p1, 1), Triple(q2.copy(tl = t, bl = m), p2, 3))
        } else {
            val l = mid(q1.bl, q2.tl)
            val m = mid(q1.br, q2.tr)
            listOf(Triple(q1.copy(bl = l, br = m), p1, 2), Triple(q2.copy(tl = l, tr = m), p2, 0))
        }
        val inks = parts.map { inkRatio(it.first, lum, w, h) }
        return parts.filterIndexed { i, _ -> inks[i] > 0.0015f || inks[i] == inks.max() }.map { (q, k, side) -> shapeOf(q, k.contour, side) }
    }

    /** 与 page 共用一条长边、大小相近的另一页 */
    private fun neighbour(page: Candidate, all: List<Candidate>, w: Int, h: Int): Candidate? {
        val inv = PageFlattener.Homography.fromUnitSquare(quadOf(page.corners, w, h), w.toFloat(), h.toFloat()).inverse()
        val area = abs(polyArea(page.corners.toList()))
        return all.filter { k ->
            if (k === page || k.score < page.score * 0.4) return@filter false
            val ratio = abs(polyArea(k.corners.toList())) / area
            if (ratio < 0.6 || ratio > 1.7) return@filter false
            val u = k.corners.map { inv.x(it.x, it.y) }
            val v = k.corners.map { inv.y(it.x, it.y) }
            // 角点顺序：左上、右上、右下、左下
            fun near(a: Double, b: Double) = abs(a - b) < 0.14
            fun touch(a: Double, b: Double) = abs(a - b) < 0.26 // 书缝阴影可能吃掉一截
            val right = touch(u[0], 1.0) && near(v[0], 0.0) && touch(u[3], 1.0) && near(v[3], 1.0) && u[1] > 1.4 && u[2] > 1.4
            val left = touch(u[1], 0.0) && near(v[1], 0.0) && touch(u[2], 0.0) && near(v[2], 1.0) && u[0] < -0.4 && u[3] < -0.4
            val below = touch(v[0], 1.0) && near(u[0], 0.0) && touch(v[1], 1.0) && near(u[1], 1.0) && v[2] > 1.4 && v[3] > 1.4
            val above = touch(v[3], 0.0) && near(u[3], 0.0) && touch(v[2], 0.0) && near(u[2], 1.0) && v[0] < -0.4 && v[1] < -0.4
            right || left || below || above
        }.maxByOrNull { it.score }
    }

    /** 页面内部（去掉四周 8%）有字的像素比例 */
    private fun inkRatio(q: Quad, lum: IntArray, w: Int, h: Int): Float {
        val hm = PageFlattener.Homography.fromUnitSquare(q, w.toFloat(), h.toFloat())
        val n = 200
        val g = IntArray(n * n) { i ->
            val x = hm.x(0.08 + 0.84 * (i % n) / n, 0.08 + 0.84 * (i / n) / n).roundToInt().coerceIn(0, w - 1)
            val y = hm.y(0.08 + 0.84 * (i % n) / n, 0.08 + 0.84 * (i / n) / n).roundToInt().coerceIn(0, h - 1)
            lum[y * w + x]
        }
        val mean = PixelOps.boxBlur(g, n, n, 8)
        return g.indices.count { g[it] < mean[it] - 22 } / (n * n).toFloat()
    }

    private fun quadOf(c: Array<Point>, w: Int, h: Int): Quad {
        fun n(p: Point) = NPoint((p.x / w).toFloat().coerceIn(0f, 1f), (p.y / h).toFloat().coerceIn(0f, 1f))
        return Quad(n(c[0]), n(c[1]), n(c[2]), n(c[3]))
    }

    /**
     * 找书缝，返回它在上边和下边的位置（0..1）。条件要同时满足，避免把一张横表或对折过的纸切开：
     *  - 从上到下有一条连续的暗沟；
     *  - 沟两侧留有空白，没有文字或表格线横穿；
     *  - 文字方向和书缝垂直（对折过的 A4 折痕和文字平行，不会误判）。
     */
    private fun findSeam(px: IntArray, quad: Quad, w: Int, h: Int, turned: Boolean): Pair<Float, Float>? {
        val hm = PageFlattener.Homography.fromUnitSquare(quad, w.toFloat(), h.toFloat())
        val n = 480
        val rect = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val s = (x + 0.5) / n
            val t = (y + 0.5) / n
            val u = if (turned) t else s
            val v = if (turned) s else t
            val ix = hm.x(u, v).roundToInt().coerceIn(0, w - 1)
            val iy = hm.y(u, v).roundToInt().coerceIn(0, h - 1)
            rect[y * n + x] = px[iy * w + ix]
        }
        val lum = PixelOps.luminance(rect)
        // 每个横条里各列的纸面亮度（取较亮的分位，越过文字）
        val bands = 16
        val bh = n / bands
        val prof = Array(bands) { b ->
            FloatArray(n) { x ->
                val v = IntArray(bh) { lum[(b * bh + it) * n + x] }
                v.sort()
                v[bh * 3 / 4].toFloat()
            }
        }
        // 暗沟深度：比左右各 2%~7% 处的纸面暗多少
        fun depth(b: Int, x: Int): Float {
            val near = (n * 0.02f).toInt()
            val far = (n * 0.07f).toInt()
            if (x < far || x >= n - far) return 0f
            var l = 0f
            var r = 0f
            for (k in near..far) {
                l += prof[b][x - k]
                r += prof[b][x + k]
            }
            val side = min(l, r) / (far - near + 1)
            return (side - prof[b][x]) / max(40f, side)
        }
        // 书缝允许略微倾斜：枚举上下两端位置，看整条沟的平均深度
        var best = 0f
        var bt = 0
        var bb = 0
        val d = Array(bands) { b -> FloatArray(n) { x -> depth(b, x) } }
        for (t in (n * 0.12f).toInt()..(n * 0.88f).toInt() step 2) for (k in -16..16 step 2) {
            val bot = t + k
            if (bot < n * 0.1f || bot > n * 0.9f) continue
            var s = 0f
            for (b in 0 until bands) s += min(0.25f, d[b][t + (bot - t) * b / (bands - 1)])
            if (s > best) { best = s; bt = t; bb = bot }
        }
        trace?.invoke("缝@${bt / n.toFloat()} 深${best / bands} turned=$turned")
        if (best / bands < 0.035f) return null
        val hit = (0 until bands).count { b ->
            val x = bt + (bb - bt) * b / (bands - 1)
            (-3..3).any { d[b].getOrElse(x + it) { 0f } > 0.02f }
        }
        trace?.invoke("连续$hit/$bands")
        if (hit < bands * 0.8f) return null
        // 书缝两侧的空白：横向明暗突变（文字、横线）应当极少
        val gap = (n * 0.012f).toInt()
        var crossing = 0
        for (y in 2 until n - 2) {
            val x = bt + (bb - bt) * y / n
            var ink = false
            for (sgn in intArrayOf(-1, 1)) {
                val xx = (x + sgn * gap * 2).coerceIn(0, n - 1)
                val here = lum[y * n + xx]
                val around = max(lum[(y - 2) * n + xx], lum[(y + 2) * n + xx])
                if (around - here > 28) ink = true
            }
            if (ink) crossing++
        }
        trace?.invoke("横穿${crossing / n.toFloat()}")
        if (crossing > n * 0.03f) return null
        // 文字方向：沿书缝垂直方向能连成行的，应多于平行方向
        val across = PageFlattener.lineCount(PageFlattener.Image(rect, n, n))
        val rot = IntArray(n * n) { i -> rect[(i % n) * n + i / n] }
        val along = PageFlattener.lineCount(PageFlattener.Image(rot, n, n))
        trace?.invoke("行$across 列$along")
        if (across < 4 || across < along) return null
        // 表格的竖线也是一条从上到下的暗线
        fun point(s0: Double, t: Double) = (if (turned) hm.x(t, s0) to hm.y(t, s0) else hm.x(s0, t) to hm.y(s0, t))
        val (ax, ay) = point(bt / n.toDouble(), 0.03)
        val (bx, by) = point(bb / n.toDouble(), 0.97)
        val (ex, ey) = point(min(0.98, (bt + bb) / 2.0 / n + 0.04), 0.5)
        val (cx, cy) = point((bt + bb) / 2.0 / n, 0.5)
        val reach = hypot(ex - cx, ey - cy).toFloat()
        val full = PixelOps.luminance(px)
        if (TableLines.isRule(full, w, h, ax.toFloat(), ay.toFloat(), bx.toFloat(), by.toFloat(), reach)) return null
        return bt / n.toFloat() to bb / n.toFloat()
    }

    // ------------------------------------------------------------------
    // 候选轮廓
    // ------------------------------------------------------------------

    private fun matOf(v: IntArray, w: Int, h: Int): Mat {
        val bytes = ByteArray(v.size) { v[it].toByte() }
        return Mat(h, w, CvType.CV_8UC1).apply { put(0, 0, bytes) }
    }

    private fun findPage(px: IntArray, lum: IntArray, w: Int, h: Int, all: MutableList<Candidate>? = null): Candidate? {
        // 最小通道：白纸三个通道都高，木桌、彩色桌布至少有一个通道低，区分度比灰度好
        val minCh = IntArray(px.size) { i -> val c = px[i]; min(PixelOps.red(c), min(PixelOps.green(c), PixelOps.blue(c))) }
        val gray = matOf(lum, w, h)
        val paper = matOf(minCh, w, h)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
        Imgproc.GaussianBlur(paper, paper, Size(7.0, 7.0), 0.0)
        val k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val k9 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(9.0, 9.0))
        var best: Candidate? = null
        fun consider(ct: Array<Point>, outline: Boolean) {
            val c = evaluate(ct, lum, w, h, outline)
            if (c != null) all?.add(c)
            if (c != null) trace?.invoke("候选 ${"%.2f".format(c.score)} " + c.corners.joinToString(" ") { "%.0f,%.0f".format(it.x, it.y) })
            if (c != null && c.score > (best?.score ?: 0.0)) best = c
        }
        for (src in listOf(paper, gray)) {
            val bin = Mat()
            Imgproc.threshold(src, bin, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
            Imgproc.morphologyEx(bin, bin, Imgproc.MORPH_CLOSE, k9)
            Imgproc.morphologyEx(bin, bin, Imgproc.MORPH_OPEN, k9)
            contours(bin).forEach { consider(it, false) }
            bin.release()
        }
        for ((lo, hi) in listOf(12.0 to 36.0, 50.0 to 130.0)) {
            val e = Mat()
            Imgproc.Canny(gray, e, lo, hi)
            Imgproc.dilate(e, e, k3)
            Imgproc.morphologyEx(e, e, Imgproc.MORPH_CLOSE, k9)
            contours(e).forEach { consider(it, false) }
            outlines(e, max(w, h)).forEach { consider(it, true) }
            e.release()
        }
        listOf(gray, paper, k3, k9).forEach { it.release() }
        return best?.takeIf { it.score > 0.10 }
    }

    private fun contours(bin: Mat): List<Array<Point>> {
        val list = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(bin, list, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        hier.release()
        val minArea = bin.rows().toDouble() * bin.cols() * 0.10
        val out = list.map { it to Imgproc.contourArea(it) }.filter { it.second > minArea }
            .sortedByDescending { it.second }.take(5).map { it.first.toArray() }
        list.forEach { it.release() }
        return out
    }

    /** 没有完全闭合的边框线：每条长线单独算一个候选，再把它们合起来算一个 */
    private fun outlines(bin: Mat, side: Int): List<Array<Point>> {
        val list = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(bin, list, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        hier.release()
        val thin = ArrayList<Array<Point>>()
        for (m in list) {
            val r = Imgproc.boundingRect(m)
            val diag = hypot(r.width.toDouble(), r.height.toDouble())
            if (diag > side * 0.2 && Imgproc.contourArea(m) < diag * side * 0.03) thin += m.toArray()
            m.release()
        }
        val single = thin.filter { it.size > side }.sortedByDescending { it.size }.take(2)
        return if (thin.size in 2..12) single + listOf(thin.flatMap { it.toList() }.toTypedArray()) else single
    }

    private fun polyArea(p: List<Point>): Double {
        var s = 0.0
        for (i in p.indices) {
            val q = p[(i + 1) % p.size]
            s += p[i].x * q.y - q.x * p[i].y
        }
        return s / 2
    }

    private fun evaluate(ct: Array<Point>, lum: IntArray, w: Int, h: Int, outline: Boolean): Candidate? {
        if (ct.size < 40) return null
        val mat = MatOfPoint(*ct)
        val hullIdx = MatOfInt()
        Imgproc.convexHull(mat, hullIdx)
        val hull = hullIdx.toArray().map { ct[it] }
        mat.release()
        hullIdx.release()
        val hull2f = MatOfPoint2f(*hull.toTypedArray())
        val peri = Imgproc.arcLength(hull2f, true)
        var poly: Array<Point> = hull.toTypedArray()
        for (eps in doubleArrayOf(0.006, 0.012, 0.02, 0.03, 0.045)) {
            val a = MatOfPoint2f()
            Imgproc.approxPolyDP(hull2f, a, eps * peri, true)
            poly = a.toArray()
            a.release()
            if (poly.size <= 12) break
        }
        hull2f.release()
        if (poly.size < 4 || poly.size > 14) return null

        // 四个角取凸包上面积最大的四边形：纸边弯了、少个角都比多边形逼近稳
        var bestArea = 0.0
        var quad: List<Point>? = null
        val n = poly.size
        for (a in 0 until n - 3) for (b in a + 1 until n - 2) for (c in b + 1 until n - 1) for (d in c + 1 until n) {
            val p = listOf(poly[a], poly[b], poly[c], poly[d])
            val s = abs(polyArea(p))
            if (s > bestArea) { bestArea = s; quad = p }
        }
        val q = order(quad ?: return null)
        for (i in 0..3) {
            val p = q[i]
            val u = q[(i + 1) % 4]
            val v = q[(i + 3) % 4]
            val l1 = hypot(u.x - p.x, u.y - p.y)
            val l2 = hypot(v.x - p.x, v.y - p.y)
            if (l1 < 20 || l2 < 20) return null
            val cos = ((u.x - p.x) * (v.x - p.x) + (u.y - p.y) * (v.y - p.y)) / (l1 * l2)
            val deg = Math.toDegrees(acos(cos.coerceIn(-1.0, 1.0)))
            if (deg < 48 || deg > 132) return null
        }
        val inv = PageFlattener.Homography.fromUnitSquare(
            Quad(NPoint(q[0].x.toFloat(), q[0].y.toFloat()), NPoint(q[1].x.toFloat(), q[1].y.toFloat()),
                NPoint(q[2].x.toFloat(), q[2].y.toFloat()), NPoint(q[3].x.toFloat(), q[3].y.toFloat())), 1f, 1f
        ).inverse()
        // 边框完整度：每条边分 24 段，看有多少段真的有轮廓（允许有小缺口）
        val bins = Array(4) { BooleanArray(24) }
        for (p in ct) {
            val (side, t, _) = sideOf(inv, p, 0.12) ?: continue
            bins[side][(t * 23.99).toInt().coerceIn(0, 23)] = true
        }
        val covered = bins.sumOf { b -> b.count { it } } / 96.0
        val fill = if (outline) polyArea(hull).let { abs(it) } / bestArea else abs(polyArea(ct.toList())) / bestArea
        trace?.invoke("  面积${"%.2f".format(bestArea / (w.toDouble() * h))} 填充${"%.2f".format(fill)} 完整${"%.2f".format(covered)} ${bins.map { b -> b.count { it } }}")
        if (fill < 0.78 || fill > 1.22 || covered < 0.72 || bins.any { b -> b.count { it } < 11 }) return null

        // 轮廓内外的明暗差：纸里面的表格框内外都是白纸，得分低；纸和桌面之间得分高
        val mx = q.sumOf { it.x } / 4
        val my = q.sumOf { it.y } / 4
        var diff = 0.0
        var strong = 0
        var used = 0
        var border = 0
        val step = max(1, ct.size / 200)
        for (i in ct.indices step step) {
            val p = ct[i]
            if (sideOf(inv, p, 0.12) == null) continue
            val a = ct[(i - 6 + ct.size) % ct.size]
            val b = ct[(i + 6) % ct.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            if (len < 4) continue
            var nx = -(b.y - a.y) / len
            var ny = (b.x - a.x) / len
            if (nx * (mx - p.x) + ny * (my - p.y) < 0) { nx = -nx; ny = -ny }
            if (p.x < 4 || p.y < 4 || p.x > w - 5 || p.y > h - 5) { border++; continue }
            fun at(d: Double): Int {
                val x = (p.x + nx * d).roundToInt().coerceIn(0, w - 1)
                val y = (p.y + ny * d).roundToInt().coerceIn(0, h - 1)
                return lum[y * w + x]
            }
            val dv = (at(6.0) + at(8.0)) / 2 - (at(-5.0) + at(-7.0)) / 2
            diff += dv.coerceIn(-60, 60)
            if (dv > 12) strong++
            used++
        }
        if (used < 20) return null
        val contrast = (diff / used / 60).coerceIn(0.0, 1.0)
        val support = strong.toDouble() / used
        val onBorder = border.toDouble() / (used + border)
        val area = bestArea / (w.toDouble() * h)
        // 常见纸张长宽比在 1.2~1.6 之间；阴影把一张纸切成两半时比例会很怪
        val l1 = hypot(q[1].x - q[0].x, q[1].y - q[0].y) + hypot(q[2].x - q[3].x, q[2].y - q[3].y)
        val l2 = hypot(q[3].x - q[0].x, q[3].y - q[0].y) + hypot(q[2].x - q[1].x, q[2].y - q[1].y)
        val ratio = max(l1, l2) / min(l1, l2)
        val shapeScore = if (ratio in 1.1..1.75) 1.0 else 0.8
        val score = area.pow(0.7) * (1 - abs(1 - fill)) * covered * shapeScore *
            (0.25 + 0.30 * contrast + 0.45 * support) * (1 - 0.6 * onBorder)
        return Candidate(q.toTypedArray(), ct, score)
    }

    /** 点属于哪条边：返回（边序号, 沿边位置 0..1, 偏离量）；离四条边都远则为 null */
    private fun sideOf(inv: PageFlattener.Homography, p: Point, maxDist: Double): Triple<Int, Double, Double>? {
        val u = inv.x(p.x, p.y)
        val v = inv.y(p.x, p.y)
        val d = doubleArrayOf(v, u - 1, v - 1, u)
        var s = 0
        for (i in 1..3) if (abs(d[i]) < abs(d[s])) s = i
        val t = if (s % 2 == 0) u else v
        return if (abs(d[s]) > maxDist || t < 0 || t > 1) null else Triple(s, t, d[s])
    }

    private fun order(p: List<Point>): List<Point> = listOf(
        p.minByOrNull { it.x + it.y }!!, p.minByOrNull { it.y - it.x }!!,
        p.maxByOrNull { it.x + it.y }!!, p.maxByOrNull { it.y - it.x }!!,
    ).let { if (it.toSet().size == 4) it else p.sortedBy { a -> Math.atan2(a.y - p.map { b -> b.y }.average(), a.x - p.map { b -> b.x }.average()) } }

    // ------------------------------------------------------------------
    // 弯曲的边
    // ------------------------------------------------------------------

    private fun fitSides(quad: Quad, contour: Array<Point>, w: Int, h: Int): Array<FloatArray?> {
        val inv = PageFlattener.Homography.fromUnitSquare(quad, w.toFloat(), h.toFloat()).inverse()
        val ts = Array(4) { ArrayList<Double>() }
        val ds = Array(4) { ArrayList<Double>() }
        for (p in contour) {
            // 纸超出画面的部分没有真实边缘
            if (p.x < 3 || p.y < 3 || p.x > w - 4 || p.y > h - 4) continue
            val (side, t, d) = sideOf(inv, p, 0.2) ?: continue
            ts[side] += t
            ds[side] += d
        }
        return Array(4) { fitCurve(ts[it], ds[it]) }
    }

    /** 两端固定为 0 的平滑曲线，稳健拟合（手指压住的缺口、撕角会被当作离群点忽略） */
    private fun fitCurve(ts: List<Double>, ds: List<Double>): FloatArray? {
        if (ts.size < 24) return null
        val n = 6
        fun basis(t: Double): DoubleArray {
            val e = t * (1 - t) * 4
            val s = 2 * t - 1
            var a = 1.0
            var b = s
            return DoubleArray(n) { val v = a * e; val c = 2 * s * b - a; a = b; b = c; v }
        }
        val rows = ts.map { basis(it) }
        val wt = DoubleArray(ts.size) { if (ts[it] in 0.0..1.0) 1.0 else 0.0 }
        var c = DoubleArray(n)
        var spread = 1.0
        repeat(8) {
            val ata = Array(n) { DoubleArray(n) }
            val atb = DoubleArray(n)
            for (i in rows.indices) for (a in 0 until n) {
                atb[a] += wt[i] * rows[i][a] * ds[i]
                for (b in 0 until n) ata[a][b] += wt[i] * rows[i][a] * rows[i][b]
            }
            for (a in 0 until n) ata[a][a] += 1e-4 * rows.size * (1 + a * a)
            c = PageFlattener.solve(ata, atb) ?: return null
            val res = DoubleArray(rows.size) { i -> abs(ds[i] - rows[i].indices.sumOf { a -> rows[i][a] * c[a] }) }
            spread = max(0.0012, res.sorted()[res.size / 2])
            for (i in wt.indices) wt[i] = if (ts[i] !in 0.0..1.0) 0.0 else if (res[i] < 2.5 * spread) 1.0 else (2.5 * spread / res[i]).let { it * it * it }
        }
        if (spread > 0.012) return null
        val out = FloatArray(65) { i -> val b = basis(i / 64.0); b.indices.sumOf { a -> b[a] * c[a] }.toFloat() }
        val peak = out.maxOf { abs(it) }
        return if (peak < 0.003f || peak > 0.2f) null else out
    }

    // ------------------------------------------------------------------
    // 收掉下层页边 / 黑边
    // ------------------------------------------------------------------

    private fun measureInset(shape: PageFlattener.Shape, lum: IntArray, w: Int, h: Int): FloatArray {
        val hm = PageFlattener.Homography.fromUnitSquare(shape.quad, w.toFloat(), h.toFloat())
        fun curve(a: FloatArray?, t: Float) = if (a == null) 0f else a[(t * (a.size - 1)).roundToInt()]
        fun at(u: Float, v: Float): Int {
            val uu = u + (1 - u) * curve(shape.left, v) + u * curve(shape.right, v)
            val vv = v + (1 - v) * curve(shape.top, u) + v * curve(shape.bottom, u)
            val x = hm.x(uu.toDouble(), vv.toDouble()).roundToInt().coerceIn(0, w - 1)
            val y = hm.y(uu.toDouble(), vv.toDouble()).roundToInt().coerceIn(0, h - 1)
            return lum[y * w + x]
        }
        val stepK = 0.0025f
        val steps = 44 // 看到 11% 深
        return FloatArray(4) { side ->
            val prof = FloatArray(steps) { k ->
                val o = k * stepK
                val v = IntArray(60) { i ->
                    val t = 0.08f + 0.84f * i / 59f
                    when (side) {
                        0 -> at(t, o)
                        1 -> at(1 - o, t)
                        2 -> at(t, 1 - o)
                        else -> at(o, t)
                    }
                }
                v.sort()
                v[42].toFloat() // 70 分位：越过文字，看纸本身的亮度
            }
            val paper = prof.slice(24 until steps).sorted()[(steps - 24) / 2]
            var edge = 0
            for (k in 0 until steps) if (prof[k] < paper * 0.90f) edge = k + 1
            val base = 0.002f
            if (edge == 0) return@FloatArray base
            // 必须是突然变亮（纸边）；书脊处的渐变阴影不裁，避免切到字
            val inner = prof[min(steps - 1, edge + 2)]
            val outer = prof[max(0, edge - 3)]
            val sharp = inner - outer > paper * 0.09f
            if (sharp && edge * stepK <= 0.05f) edge * stepK + 0.003f else base
        }
    }
}
