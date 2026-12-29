package com.purescan.pro.utils

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 竖向也弯着的纸（装订本翻到背面那页最常见）：文字行拉平以后，字还是歪的，像斜体，左边距弯成弧线。
 * 这里量出页面各处的字朝哪边斜、斜多少——把一行字按不同角度错开再往下压，竖笔画对得最齐的那个角度就是答案——
 * 再沿页面从上到下累加，得到每一点该往左右挪多少。
 */
internal object PageShear {

    private const val BANDS = 12
    private const val STEP = 0.02f
    private const val RANGE = 15 // ±0.30，约 17 度
    private const val FINE = 4

    /** 每一点应当从左右方向的哪里取：at(x, y) 是位移，单位为页宽的比例，x、y 为 0..1 */
    class Field(private val s: Array<FloatArray>, private val ratio: Float) {
        /** 从页面正中往上往下累加的位移，64 格 */
        private val sum = Array(2) { k ->
            FloatArray(65).also { a ->
                for (j in 33..64) a[j] = a[j - 1] + (slope(k, (j - 0.5f) / 64f)) / 64f * ratio
                for (j in 31 downTo 0) a[j] = a[j + 1] - (slope(k, (j + 0.5f) / 64f)) / 64f * ratio
            }
        }
        var shift = 0f

        private fun slope(k: Int, y: Float): Float {
            val f = (y * BANDS - 0.5f).coerceIn(0f, BANDS - 1.001f)
            val i = f.toInt()
            return s[k][i] + (s[k][i + 1] - s[k][i]) * (f - i)
        }

        fun at(x: Float, y: Float): Float {
            val f = (y.coerceIn(0f, 1f) * 64f).coerceAtMost(63.999f)
            val i = f.toInt()
            val l = sum[0][i] + (sum[0][i + 1] - sum[0][i]) * (f - i)
            val r = sum[1][i] + (sum[1][i + 1] - sum[1][i]) * (f - i)
            // 两半的中心大约在页宽 0.28 和 0.72 处
            return shift + l + (r - l) * ((x - 0.28f) / 0.44f).coerceIn(-0.4f, 1.4f)
        }
    }

    /** @return null 表示字本来就是正的，或者看不准（手写、字太少），不动 */
    fun estimate(img: PageFlattener.Image, lines: List<PageFlattener.TextLine>): Field? {
        if (lines.size < 5) return null
        val w = img.w
        val h = img.h
        val n = RANGE * 2 + 1
        val curves = arrayOfNulls<Array<FloatArray?>>(lines.size)
        PixelOps.parallelRows(lines.size, 1) { li -> curves[li] = arrayOf(curve(img, lines[li], false), curve(img, lines[li], true)) }
        val thick = lines.map { it.thick }.sorted()[lines.size / 2]
        // 每半行字各量一个斜度。纸边、桌面的花纹也会混在“行”里，得先挑出去
        class Seen(val y: Float, val slope: Float, val len: Float)
        val good = Array(2) { ArrayList<Seen>() }
        lines.forEachIndexed { li, l ->
            if (l.thick < thick * 0.6f || l.thick > thick * 2f) return@forEachIndexed
            for (k in 0..1) {
                val e = curves[li]?.get(k) ?: continue
                val own = e.copyOf(n)
                val j = own.indices.maxByOrNull { own[it] }!!
                val peak = own[j] / own.sorted()[n / 2]
                // 印刷字的竖笔画一对齐就比较尖；手写字、图片不尖，一条直直的纸边又尖得过头
                if (peak < 1.22f || peak > 3.6f || j < 2 || j > n - 3) continue
                val d = 0.5f * (own[j - 1] - own[j + 1]) / (own[j - 1] - 2 * own[j] + own[j + 1])
                good[k] += Seen(l.ys.average().toFloat(), (j - RANGE + d) * STEP, e[n])
            }
        }
        val slope = Array(2) { FloatArray(BANDS) { Float.NaN } }
        var seen = 0
        var bent = 0f
        val rows = HashSet<Float>()
        for (k in 0..1) {
            // 纸是慢慢弯过去的：和上下几行差得太多的不可信
            val near = good[k].filter { a ->
                val o = good[k].filter { it !== a }.sortedBy { abs(it.y - a.y) }.take(4).map { it.slope }.sorted()
                o.size >= 3 && abs(a.slope - (o[(o.size - 1) / 2] + o[o.size / 2]) / 2f) < 0.12f
            }
            near.forEach { rows += it.y }
            for (b in 0 until BANDS) {
                val c = (b + 0.5f) / BANDS
                val at = near.filter { abs(it.y - c) < 0.075f }.sortedBy { it.slope }
                if (at.isEmpty()) continue
                val half = at.sumOf { it.len.toDouble() } / 2
                var t = 0.0
                slope[k][b] = at.first { t += it.len; t >= half }.slope
                seen++
                bent = max(bent, abs(slope[k][b]))
            }
        }
        // 只量到零星几行就去推整页，会把本来正的弄歪
        if (seen < 4 || rows.size < 6 || bent < 0.045f) return null
        // 一边没字就照另一边，上下没字就照最近的
        for (b in 0 until BANDS) for (k in 0..1) if (slope[k][b].isNaN() && !slope[1 - k][b].isNaN()) slope[k][b] = slope[1 - k][b]
        for (k in 0..1) {
            val known = (0 until BANDS).filter { !slope[k][it].isNaN() }
            if (known.isEmpty()) return null
            for (b in 0 until BANDS) if (b !in known) {
                val lo = known.lastOrNull { it < b }
                val hi = known.firstOrNull { it > b }
                slope[k][b] = when {
                    // 夹在中间的按两头估；最上、最下没量到的，离得越远越不敢动
                    lo != null && hi != null -> slope[k][lo] + (slope[k][hi] - slope[k][lo]) * (b - lo) / (hi - lo)
                    lo != null -> slope[k][lo] * max(0f, 1f - (b - lo) / 3f)
                    else -> slope[k][hi!!] * max(0f, 1f - (hi - b) / 3f)
                }
            }
            val c = slope[k].copyOf()
            for (b in 0 until BANDS) slope[k][b] = (c[max(0, b - 1)] + 2 * c[b] + c[min(BANDS - 1, b + 1)]) / 4f
        }
        val f = Field(slope, h.toFloat() / w)
        // 挪完之后整块文字还放在原来那么宽的地方，别挤出纸外
        var lo = 1f; var hi = 0f; var lo0 = 1f; var hi0 = 0f
        for (l in lines) {
            val y = l.ys.average().toFloat()
            val a = l.xs.first(); val b = l.xs.last()
            lo0 = min(lo0, a); hi0 = max(hi0, b)
            lo = min(lo, a - f.at(a, y)); hi = max(hi, b - f.at(b, y))
        }
        f.shift = (lo + hi) / 2f - (lo0 + hi0) / 2f
        for (i in 0..8) for (x in 0..4) if (abs(f.at(x / 4f, i / 8f)) > 0.16f) return null
        return f
    }

    /** 一行字的左半 / 右半：各个角度下竖笔画对齐的程度（已除以平均值），最后一个数是这段的长度 */
    private fun curve(img: PageFlattener.Image, l: PageFlattener.TextLine, right: Boolean): FloatArray? {
        val w = img.w
        val h = img.h
        val half = ((l.thick * h) / 2f + 1.5f).roundToInt().coerceIn(3, 26)
        val from = max((l.xs.first() * w).roundToInt() - 3, if (right) w / 2 else 0)
        val to = min((l.xs.last() * w).roundToInt() + 3, if (right) w - 1 else w / 2 - 1)
        val len = to - from
        if (len < 40 || half < 3) return null
        val rows = half * 2 + 1
        // 这一段的纸有多亮
        val ink = Array(rows) { FloatArray(len) }
        var paper = 0
        val hist = IntArray(256)
        var li = 0
        val line = IntArray(len)
        for (x in 0 until len) {
            val fx = (from + x + 0.5f) / w
            while (li < l.xs.size - 2 && l.xs[li + 1] < fx) li++
            val t = ((fx - l.xs[li]) / (l.xs[li + 1] - l.xs[li]).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
            line[x] = ((l.ys[li] + (l.ys[li + 1] - l.ys[li]) * t) * h).roundToInt()
        }
        for (r in 0 until rows) for (x in 0 until len) {
            val y = (line[x] + r - half).coerceIn(0, h - 1)
            val v = PixelOps.lumOf(img.px[y * w + from + x])
            ink[r][x] = v.toFloat()
            hist[v]++
        }
        var left = rows * len * 0.3f
        for (v in 255 downTo 0) { left -= hist[v]; if (left <= 0) { paper = v; break } }
        for (r in 0 until rows) for (x in 0 until len) ink[r][x] = max(0f, paper - 10f - ink[r][x])
        // 横向细分四倍，错开时按细分格取整，不会因为插值让某个角度占便宜
        val fine = Array(rows) { r ->
            FloatArray(len * FINE) { i ->
                val p = (i + 0.5f) / FINE - 0.5f
                val a = floor(p).toInt()
                val t = p - a
                fun g(k: Int) = ink[r][k.coerceIn(0, len - 1)]
                val c0 = g(a - 1); val c1 = g(a); val c2 = g(a + 1); val c3 = g(a + 2)
                c1 + 0.5f * t * (c2 - c0 + t * (2 * c0 - 5 * c1 + 4 * c2 - c3 + t * (3 * (c1 - c2) + c3 - c0)))
            }
        }
        val pad = (half * RANGE * STEP * FINE).roundToInt() + 4
        val out = FloatArray(RANGE * 2 + 2)
        val p = FloatArray(len * FINE + pad * 2)
        var total = 0f
        for (i in 0 until RANGE * 2 + 1) {
            p.fill(0f)
            val t = (i - RANGE) * STEP
            for (r in 0 until rows) {
                val d = pad - ((r - half) * t * FINE).roundToInt()
                val f = fine[r]
                for (x in f.indices) p[x + d] += f[x]
            }
            var s = 0f
            for (x in 6 until p.size) { val v = p[x] - p[x - 6]; s += v * v }
            out[i] = s
            total += s
        }
        if (total <= 0f) return null
        val mean = total / (RANGE * 2 + 1)
        for (i in 0 until RANGE * 2 + 1) out[i] /= mean
        out[RANGE * 2 + 1] = len.toFloat()
        return out
    }

    /** 在已有方案上再叠加左右挪动 */
    fun plan(base: PageFlattener.Plan, f: Field): PageFlattener.Plan = PageFlattener.Plan(base.w, base.h) { x, y, out ->
        base.map.map(x + f.at(x / base.w, y / base.h) * base.w, y, out)
    }
}
