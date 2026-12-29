package com.purescan.pro.utils

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 分清“书缝”和“表格竖线”。两者都是从上到下的一条暗线，区别在于：
 * 表格的横线会穿过竖线，或者顶到竖线上；装订本两页之间隔着页边空白，不会有横线连过去。
 * 只数条数，不看占多少高度，所以行很少的表也认得出来。
 */
internal object TableLines {

    var trace: ((String) -> Unit)? = null

    /**
     * 从 (x0, y0) 到 (x1, y1) 的这条暗线是不是表格里的线。坐标是像素。
     * @param reach 往两边各看多远
     */
    fun isRule(lum: IntArray, w: Int, h: Int, x0: Float, y0: Float, x1: Float, y1: Float, reach: Float): Boolean {
        if (hypot(x1 - x0, y1 - y0) < 40 || reach < 6) return false
        val here = count(lum, w, h, x0, y0, x1, y1, reach)
        if (enough(here)) return true
        // 有影子时，暗线的位置会量偏：附近若有一条细竖线，对准了再数一次
        val (a, b) = centre(lum, w, h, x0, y0, x1, y1, reach) ?: return false
        return enough(count(lum, w, h, a.first, a.second, b.first, b.second, reach))
    }

    /** 横线穿过三条就算；有合并单元格时，一边的横线只顶到竖线上，但上下边框仍是穿过的 */
    private fun enough(n: Pair<Int, Int>) = n.first >= 3 || n.first >= 2 && n.second >= 4

    /** 穿过暗线的横线条数、至少顶到一边的条数 */
    private fun count(lum: IntArray, w: Int, h: Int, x0: Float, y0: Float, x1: Float, y1: Float, reach: Float): Pair<Int, Int> {
        val len = hypot(x1 - x0, y1 - y0)
        val dx = (x1 - x0) / len
        val dy = (y1 - y0) / len
        /** 沿暗线走 s、往旁边偏 o 处的亮度；画面外为 -1 */
        fun at(s: Float, o: Float): Int {
            val x = (x0 + dx * s + dy * o).roundToInt()
            val y = (y0 + dy * s - dx * o).roundToInt()
            return if (x < 0 || y < 0 || x >= w || y >= h) -1 else lum[y * w + x]
        }
        /** 这一点是不是在一条细横线上：比沿暗线方向前后几个像素都暗 */
        fun dark(s: Float, o: Float): Boolean {
            val a = at(s - 5, o)
            val b = at(s + 5, o)
            val c = min(at(s, o), min(at(s - 1, o), at(s + 1, o)))
            if (a < 0 || b < 0 || c < 0) return false
            val side = min(a, b)
            return side - c > max(9f, side * 0.07f)
        }
        val near = max(3f, reach * 0.25f) // 躲开暗线本身
        val n = 8
        val size = len.toInt()
        val off = FloatArray(2 * n) { i -> (near + (reach - near) * (i % n) / (n - 1)) * if (i < n) -1 else 1 }
        // 每个点只算一次，下面试各种斜度时直接查
        val hit = Array(2 * n) { i -> BooleanArray(size) { s -> dark(s.toFloat(), off[i]) } }
        var both = 0
        var touch = 0
        var lastBoth = -99
        var lastTouch = -99
        for (s in 6 until size - 6) {
            var l = 0
            var r = 0
            // 透视、斜着的影子都会让暗线和横线不垂直
            for (k in -12..12) {
                var a = 0
                var b = 0
                for (i in 0 until 2 * n) {
                    val at = (s + off[i] * k * 0.03f).roundToInt()
                    if (at in 0 until size && hit[i][at]) if (i < n) a++ else b++
                }
                if (min(a, b) > min(l, r) || min(a, b) == min(l, r) && a + b > l + r) { l = a; r = b }
            }
            if (min(l, r) >= n - 1) { if (s - lastBoth > 8) both++; lastBoth = s }
            if (max(l, r) >= n) { if (s - lastTouch > 8) touch++; lastTouch = s }
        }
        trace?.invoke("横线穿过$both 顶到$touch")
        return both to touch
    }

    /** 在附近找一条细竖线（两旁几个像素就恢复成纸的亮度；书缝的阴影是慢慢变亮的，不会被找到） */
    private fun centre(
        lum: IntArray, w: Int, h: Int, x0: Float, y0: Float, x1: Float, y1: Float, reach: Float
    ): Pair<Pair<Float, Float>, Pair<Float, Float>>? {
        val len = hypot(x1 - x0, y1 - y0)
        val nx = (y1 - y0) / len
        val ny = -(x1 - x0) / len
        val m = reach.toInt()
        val n = 40
        // 先算好每一处“比左右都暗多少”，再试各种斜度
        val thin = Array(n) { i ->
            val t = (i + 0.5f) / n
            val cx = x0 + (x1 - x0) * t
            val cy = y0 + (y1 - y0) * t
            val v = IntArray(2 * m + 13) { k ->
                val o = k - m - 6
                val x = (cx + nx * o).roundToInt()
                val y = (cy + ny * o).roundToInt()
                if (x < 0 || y < 0 || x >= w || y >= h) -1 else lum[y * w + x]
            }
            IntArray(2 * m + 1) { k ->
                val a = v[k]
                val b = v[k + 12]
                val c = min(v[k + 6], min(v[k + 5], v[k + 7]))
                if (a < 0 || b < 0 || c < 0) 0 else (min(a, b) - c).coerceIn(0, 60)
            }
        }
        var best = 0
        var from = 0
        var to = 0
        for (a in 0..2 * m) for (b in max(0, a - m)..min(2 * m, a + m)) {
            var sum = 0
            for (i in 0 until n) sum += thin[i][(a + (b - a) * (i + 0.5f) / n).toInt()]
            if (sum > best) { best = sum; from = a - m; to = b - m }
        }
        if (best < n * 7) return null
        return (x0 + nx * from to y0 + ny * from) to (x1 + nx * to to y1 + ny * to)
    }

    /** 找到的“纸”是不是切在了表格中间：真的纸边上不会有好几条横线穿过去 */
    fun cutsTable(lum: IntArray, w: Int, h: Int, q: Quad): Boolean {
        val p = listOf(q.tl, q.tr, q.br, q.bl)
        val reach = max(8f, min(w, h) * 0.02f)
        return p.indices.any { i ->
            val a = p[i]
            val b = p[(i + 1) % 4]
            // 贴着画面边的那几条不用看
            fun out(v: Float, o: Float) = v < 0.02f && o < 0.02f || v > 0.98f && o > 0.98f
            if (out(a.x, b.x) || out(a.y, b.y)) return@any false
            if (hypot((b.x - a.x) * w, (b.y - a.y) * h) < 40) return@any false
            count(lum, w, h, a.x * w, a.y * h, b.x * w, b.y * h, reach).first >= 3
        }
    }
}
