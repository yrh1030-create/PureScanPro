package com.purescan.pro.utils

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 认出页面图里不是纸的地方：桌面、手指、压在旁边的东西。它们总是从图的边上往里伸 */
internal object SideTrim {

    const val CELL = 4

    /**
     * 不是纸的区域，按 4 像素一格。每格看最亮的那部分像素：印章、文字的缝隙里总有白纸露出来，桌面和手指则整格都是有颜色的或黑的。
     * 占得太多（整页彩印、封面照片）就当没认出来，返回 null。
     */
    class Outside(val cw: Int, val ch: Int, val cell: BooleanArray) {
        fun at(x: Int, y: Int) = cell[min(ch - 1, y / CELL) * cw + min(cw - 1, x / CELL)]
        /**
         * 这一侧露着桌面或旁页时，纸边以外每一行有多少像素；没露就是 null。
         * 从下面伸进来的手指只占几行，不能把手指左边的字也当成纸外面。
         */
        fun margin(right: Boolean): IntArray? {
            fun k(i: Int, j: Int) = j * cw + if (right) cw - 1 - i else i
            val d = IntArray(ch) { j ->
                var x = 0
                for (i in 0 until cw * 3 / 10) if (cell[k(i, j)]) { x = (i + 1) * CELL }
                x
            }
            val some = d.filter { it > 0 }.sorted()
            // 大半页高都看得到纸边，才说得准整条边在哪
            if (some.size < ch * 0.55f) return null
            val usual = some[some.size * 4 / 10]
            return IntArray(ch) { j -> if (d[j] in usual..usual * 3 / 2 + 4 * CELL) d[j] else usual }
        }
    }

    fun outside(img: PageFlattener.Image): Outside? {
        val w = img.w
        val h = img.h
        val cw = (w + CELL - 1) / CELL
        val ch = (h + CELL - 1) / CELL
        val r = FloatArray(cw * ch)
        val g = FloatArray(cw * ch)
        val b = FloatArray(cw * ch)
        PixelOps.parallelRows(ch) { j ->
            val hist = IntArray(256)
            for (i in 0 until cw) {
                hist.fill(0)
                val x1 = min(w, i * CELL + CELL)
                val y1 = min(h, j * CELL + CELL)
                var n = 0
                for (y in j * CELL until y1) for (x in i * CELL until x1) { hist[PixelOps.lumOf(img.px[y * w + x])]++; n++ }
                var left = max(1, n / 4)
                var lim = 0
                for (v in 255 downTo 0) { left -= hist[v]; if (left <= 0) { lim = v; break } }
                var sr = 0f; var sg = 0f; var sb = 0f; var m = 0
                for (y in j * CELL until y1) for (x in i * CELL until x1) {
                    val c = img.px[y * w + x]
                    if (PixelOps.lumOf(c) >= lim) { sr += PixelOps.red(c); sg += PixelOps.green(c); sb += PixelOps.blue(c); m++ }
                }
                val k = j * cw + i
                r[k] = sr / max(1, m); g[k] = sg / max(1, m); b[k] = sb / max(1, m)
            }
        }
        // 纸的颜色：页面中间那一片的中位数
        val mid = ArrayList<Int>()
        for (j in ch / 6 until ch * 5 / 6) for (i in cw / 4 until cw * 3 / 4) mid += j * cw + i
        if (mid.size < 50) return null
        fun med(f: (Int) -> Float) = mid.map(f).sorted()[mid.size / 2]
        fun lum(k: Int) = 0.3f * r[k] + 0.59f * g[k] + 0.11f * b[k]
        val pl = med(::lum).coerceAtLeast(30f)
        val rg = med { r[it] / max(8f, g[it]) }
        val bg = med { b[it] / max(8f, g[it]) }
        val odd = BooleanArray(cw * ch) { k ->
            val l = lum(k)
            val tint = max(abs(r[k] / max(8f, g[k]) / rg - 1f), abs(b[k] / max(8f, g[k]) / bg - 1f))
            // 亮处的木头桌面和纸差不多亮，只是明显偏黄
            val wood = r[k] > g[k] * rg * 1.06f && b[k] < g[k] * bg * 0.83f
            // 骑缝章也从边上伸进来，但那是正红色
            val seal = r[k] > 1.6f * g[k] && r[k] > 1.6f * b[k] && l > pl * 0.3f
            !seal && l < pl * 0.36f || !seal && l > 22f && tint > 0.17f && (tint > 0.26f || l < pl * 0.8f || wood)
        }
        // 只要从边上连进来的
        val out = BooleanArray(cw * ch)
        // 照片以外补的白：桌面和图边之间隔着它时，要能穿过去
        val fill = PixelOps.lumOf(PageFlattener.BLANK)
        val blank = BooleanArray(cw * ch) { abs(r[it] - fill) < 0.6f && abs(g[it] - fill) < 0.6f && abs(b[it] - fill) < 0.6f }
        val open = PixelOps.dilate(blank, cw, ch, 2)
        val been = BooleanArray(cw * ch)
        val stack = ArrayDeque<Int>()
        fun push(i: Int, j: Int) {
            if (i < 0 || j < 0 || i >= cw || j >= ch) return
            val k = j * cw + i
            if (been[k] || !odd[k] && !open[k]) return
            been[k] = true
            out[k] = odd[k]
            stack.addLast(k)
        }
        for (i in 0 until cw) for (d in 0..4) { push(i, d); push(i, ch - 1 - d) }
        for (j in 0 until ch) for (d in 0..4) { push(d, j); push(cw - 1 - d, j) }
        while (stack.isNotEmpty()) {
            val k = stack.removeLast()
            val i = k % cw
            val j = k / cw
            for (dj in -1..1) for (di in -1..1) push(i + di, j + dj)
        }
        val n = out.count { it }
        if (n < 10 || n > cw * ch * 0.3f) return null
        return Outside(cw, ch, out)
    }

    /** 左右各收掉页宽的多少 */
    data class Cut(val left: Float, val right: Float)

    /** 比 A4 宽出来的那部分，如果正好是桌面、旁边一页，就收掉；绝不碰到文字 */
    fun find(look: PageFlattener.Image, lines: List<PageFlattener.TextLine>, shear: PageShear.Field?): Cut? {
        val a4 = 210f / 297f
        val aspect = look.w / look.h.toFloat()
        if (aspect < a4 * 1.05f || aspect > 1f || lines.isEmpty()) return null
        val out = outside(look) ?: return null
        val extra = 1f - a4 / aspect
        fun side(right: Boolean): Float {
            val d = (out.margin(right) ?: return 0f).sorted()
            return d[d.size * 7 / 10] / look.w.toFloat()
        }
        fun x(l: PageFlattener.TextLine, v: Float) = if (shear == null) v else v - shear.at(v, l.ys.average().toFloat())
        val textL = lines.minOf { x(it, it.xs.first()) } - 0.02f
        val textR = 1f - lines.maxOf { x(it, it.xs.last()) } - 0.02f
        var l = min(side(false), textL).coerceAtLeast(0f)
        var r = min(side(true), textR).coerceAtLeast(0f)
        if (l + r > extra) { val k = extra / (l + r); l *= k; r *= k }
        return if (l + r < 0.01f) null else Cut(l, r)
    }

    fun plan(base: PageFlattener.Plan, c: Cut): PageFlattener.Plan {
        val dx = c.left * base.w
        return PageFlattener.Plan((base.w * (1 - c.left - c.right)).toInt(), base.h) { x, y, out -> base.map.map(x + dx, y, out) }
    }
}
