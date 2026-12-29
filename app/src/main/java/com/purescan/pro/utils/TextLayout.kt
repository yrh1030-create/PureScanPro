package com.purescan.pro.utils

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * 靠文字来分页、定纸边。纸边看不清（浅色桌面、纸伸出画面、只拍进来半页）时，[PageDetector] 会失灵，
 * 但文字行总是看得见的：
 *  - 左右两块字之间有一条从上到下的空白，那里又有书缝的明暗，就是摊开的两页；
 *  - 从每块字往外走，第一条贯通的明暗分界就是纸边；走出画面还没有，说明纸伸到画面外了。
 */
internal object TextLayout {

    /** 测试时用来看判断依据 */
    var trace: ((String) -> Unit)? = null

    /** 一行字：左右两端和字高（像素） */
    private class Row(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val h: Float) {
        val cx get() = (x0 + x1) / 2
        val cy get() = (y0 + y1) / 2
        val len get() = hypot(x1 - x0, y1 - y0)
        val slope get() = (y1 - y0) / max(1f, x1 - x0)
    }

    /** 斜线 x = a + b·(y - 画面中线) */
    private class Cut(val a: Float, val b: Float)

    /** @param split 找到了书缝；为 false 时只有一页 */
    class Found(val pages: List<Quad>, val split: Boolean)

    /**
     * @param img 照片缩略图，boxes 是在它上面找到的文字行
     * @param split 只关心要不要分开：没有书缝时返回 null，不再去找单页的纸边
     */
    fun find(img: PageFlattener.Image, boxes: List<OcrEngine.Box>, split: Boolean): Found? {
        val flatLen = boxes.sumOf { if (it.w > it.h * 2) it.w.toDouble() else 0.0 }
        val tallLen = boxes.sumOf { if (it.h > it.w * 2) it.h.toDouble() else 0.0 }
        if (tallLen <= flatLen) return upright(img, boxes.mapNotNull { row(it, false, 0) }, split)
        // 照片是横着的：转 90° 再看，结果转回来。分出的两页按照片里的上下顺序
        val w = img.h
        val h = img.w
        val turned = PageFlattener.Image(IntArray(w * h) { i -> img.px[(i % w) * img.w + (img.w - 1 - i / w)] }, w, h)
        val r = upright(turned, boxes.mapNotNull { row(it, true, img.w) }, split) ?: return null
        fun back(p: NPoint) = NPoint(1 - p.y, p.x)
        return Found(r.pages.map { q -> Quad(back(q.bl), back(q.tl), back(q.tr), back(q.br)) }, r.split)
    }

    private fun row(b: OcrEngine.Box, tall: Boolean, w: Int): Row? {
        if (!tall) {
            if (b.w < b.h * 1.6f) return null
            val dx = cos(b.angle) * b.w / 2
            val dy = sin(b.angle) * b.w / 2
            return Row(b.cx - dx, b.cy - dy, b.cx + dx, b.cy + dy, b.h)
        }
        if (b.h < b.w * 1.6f) return null
        // 沿行方向是 (-sin, cos)；转 90° 后 (x, y) -> (y, w - x)
        val dx = -sin(b.angle) * b.h / 2
        val dy = cos(b.angle) * b.h / 2
        return Row(b.cy - dy, w - (b.cx - dx), b.cy + dy, w - (b.cx + dx), b.w)
    }

    private fun upright(img: PageFlattener.Image, rows: List<Row>, split: Boolean): Found? {
        if (rows.size < 5) return null
        // 明暗在更小的图上看，噪点和笔画影响小
        val f = max(1, max(img.w, img.h) / 600)
        val low = Look(PageFlattener.shrink(img, f), f)
        val cut = gutter(rows, img.w, img.h)?.let { seam(img, low, rows, it) }
        if (cut == null) {
            if (split) return null
            val q = page(low, rows, img.w, img.h, null, null) ?: return null
            return Found(listOf(q.quad), false)
        }
        fun side(r: Row) = r.cx < cut.a + cut.b * (r.cy - img.h / 2f)
        val (l, r) = rows.partition(::side)
        val a = page(low, l, img.w, img.h, null, cut) ?: return null
        val b = page(low, r, img.w, img.h, cut, null) ?: return null
        trace?.invoke("左页宽${a.width.toInt()}${if (a.cutOff) " 没拍全" else ""} 右页宽${b.width.toInt()}${if (b.cutOff) " 没拍全" else ""}")
        // 旁边那页只拍进来一部分，字都断了：只要完整的这页
        if (b.cutOff && !a.cutOff && b.width < a.width * 0.8f) return Found(listOf(a.quad), true)
        if (a.cutOff && !b.cutOff && a.width < b.width * 0.8f) return Found(listOf(b.quad), true)
        return Found(listOf(a.quad, b.quad), true)
    }

    // ------------------------------------------------------------------
    // 书缝
    // ------------------------------------------------------------------

    private class Gap(val cut: Cut, val half: Float, val top: Float, val bottom: Float)

    /** 两块字之间最宽的、没有任何一行跨过去的竖直空白 */
    private fun gutter(rows: List<Row>, w: Int, h: Int): Gap? {
        val total = rows.sumOf { it.len.toDouble() }.toFloat()
        val lineH = rows.map { it.h }.sorted()[rows.size / 2]
        var best: Gap? = null
        var bestScore = 0f
        val step = max(2, w / 320)
        for (bi in -14..14) {
            val b = bi * 0.02f
            var a = w * 0.1f
            while (a < w * 0.9f) {
                var gapL = Float.MAX_VALUE
                var gapR = Float.MAX_VALUE
                var nl = 0
                var nr = 0
                var lenL = 0f
                var lenR = 0f
                var topL = Float.MAX_VALUE
                var topR = Float.MAX_VALUE
                var botL = 0f
                var botR = 0f
                var over = 0
                for (r in rows) {
                    val g = a + b * (r.cy - h / 2f)
                    if (r.x1 < g) {
                        gapL = min(gapL, g - r.x1); nl++; lenL += r.len
                        topL = min(topL, r.cy); botL = max(botL, r.cy)
                    } else if (r.x0 > g) {
                        gapR = min(gapR, r.x0 - g); nr++; lenR += r.len
                        topR = min(topR, r.cy); botR = max(botR, r.cy)
                    } else if (++over > rows.size / 40) break
                }
                val top = max(topL, topR)
                val bottom = min(botL, botR)
                val both = max(botL, botR) - min(topL, topR)
                if (over <= rows.size / 40 && nl >= 4 && nr >= 4 && min(lenL, lenR) > total * 0.1f && bottom - top > both * 0.5f) {
                    // 居中、宽的空白优先
                    val half = min(gapL, gapR)
                    val s = half - over * lineH
                    if (half > lineH * 0.25f && s > bestScore) {
                        bestScore = s
                        best = Gap(Cut(a, b), half, top, bottom)
                    }
                }
                a += step
            }
        }
        trace?.invoke("空白 " + (best?.let { "x=${it.cut.a.toInt()} 斜${it.cut.b} 半宽${it.half.toInt()} 字高${lineH.toInt()}" } ?: "没有") + " 共${rows.size}行")
        return best
    }

    /**
     * 空白里要真有书缝才算两页：从上到下一条暗沟或明暗分界，或者两边的字明显不在一个方向上。
     * 一张纸上分两栏的试卷、横表没有这些，不会被切开。
     */
    private fun seam(img: PageFlattener.Image, low: Look, rows: List<Row>, gap: Gap): Cut? {
        val w = img.w
        val h = img.h
        val n = 60
        val y0 = gap.top
        val y1 = gap.bottom
        var best: Cut? = null
        var bestScore = 0f
        var bestHit = 0f
        // 书缝深处会吃掉一点字边，所以比空白略宽一些地找
        val reach = gap.half * 1.1f + 4f
        val dv = FloatArray(n)
        for (bi in -6..6) for (k in -24..24) {
            val c = Cut(gap.cut.a + reach * k / 24f, gap.cut.b + bi * 0.012f)
            var m = 0
            for (i in 0 until n) {
                val y = y0 + (y1 - y0) * (i + 0.5f) / n
                val x = c.a + c.b * (y - h / 2f)
                val here = low.at(x, y)
                val l = low.at(x - 6f * low.f, y)
                val r = low.at(x + 6f * low.f, y)
                if (here < 0 || l < 0 || r < 0) continue
                val side = min(l, r)
                val valley = (side - here) / max(60f, side)
                val stepV = abs(l - r) / max(60f, max(l, r))
                dv[m++] = max(valley, stepV)
            }
            if (m < n * 0.7f) continue
            val v = dv.copyOf(m).also { it.sort() }
            val s = v[m * 2 / 5]
            if (s > bestScore) { bestScore = s; best = c; bestHit = v.count { it > 0.012f } / m.toFloat() }
        }
        fun lean(left: Boolean): Float? {
            val v = rows.filter { (it.cx < gap.cut.a + gap.cut.b * (it.cy - h / 2f)) == left && it.len > it.h * 5 && it.cy in y0..y1 }.map { it.slope }.sorted()
            return if (v.size < 4) null else v[v.size / 2]
        }
        val turn = lean(true)?.let { a -> lean(false)?.let { b -> abs(a - b) } } ?: 0f
        val lines = ruled(low, gap, h)
        trace?.invoke("书缝 深${"%.3f".format(bestScore)} 连续${"%.2f".format(bestHit)} 两边夹角${"%.1f".format(turn * 180 / PI)}° 横线${"%.2f".format(lines)}")
        if (lines > 0.05f) return null
        val shade = bestScore > 0.022f && bestHit > 0.7f
        val askew = turn > tan(2.0 / 180 * PI).toFloat() && bestScore > 0.008f
        if (!shade && !askew) return null
        val cut = best ?: gap.cut
        fun x(y: Float) = cut.a + cut.b * (y - h / 2f)
        // 上下多看一些，把首尾的边框也数进去
        val more = (y1 - y0) * 0.25f
        val from = max(0f, y0 - more)
        val to = min(h - 1f, y1 + more)
        if (TableLines.isRule(PixelOps.luminance(img.px), w, h, x(from), from, x(to), to, max(12f, min(gap.half * 0.8f, w * 0.04f)))) return null
        return cut
    }

    /** 空白处有多少横线穿过（表格） */
    private fun ruled(low: Look, gap: Gap, h: Int): Float {
        var lines = 0
        var all = 0
        var y = gap.top
        while (y < gap.bottom) {
            val x = gap.cut.a + gap.cut.b * (y - h / 2f)
            var hit = 0
            for (k in -2..2) {
                val xx = x + gap.half * 0.35f * k
                val c = low.at(xx, y)
                val around = min(low.at(xx, y - 3f * low.f), low.at(xx, y + 3f * low.f))
                if (c >= 0 && around - c > 14) hit++
            }
            if (hit >= 4) lines++
            all++
            y += low.f
        }
        return if (all == 0) 0f else lines / all.toFloat()
    }

    // ------------------------------------------------------------------
    // 从文字往外找纸边
    // ------------------------------------------------------------------

    private class Page(val quad: Quad, val width: Float, val cutOff: Boolean)

    /** 缩小、略微模糊的亮度和颜色；坐标仍用原缩略图的像素 */
    private class Look(small: PageFlattener.Image, val f: Int) {
        val w = small.w
        val h = small.h
        private val ch = Array(3) { c ->
            PixelOps.boxBlur(IntArray(small.px.size) { i -> (small.px[i] shr (16 - 8 * c)) and 0xFF }, w, h, 1)
        }

        /** 亮度；在画面外返回 -1 */
        fun at(x: Float, y: Float): Float {
            val i = index(x, y)
            return if (i < 0) -1f else (77 * ch[0][i] + 150 * ch[1][i] + 29 * ch[2][i]) / 256f
        }

        fun index(x: Float, y: Float): Int {
            val xx = (x / f).toInt()
            val yy = (y / f).toInt()
            return if (x < 0 || y < 0 || xx >= w || yy >= h) -1 else yy * w + xx
        }

        /** 两点颜色差（取差得最多的通道） */
        fun diff(i: Int, j: Int): Int = max(abs(ch[0][i] - ch[0][j]), max(abs(ch[1][i] - ch[1][j]), abs(ch[2][i] - ch[2][j])))
    }

    /** 直线：过点 (x, y)，方向 (dx, dy) */
    private class Edge(val x: Float, val y: Float, val dx: Float, val dy: Float, val real: Boolean)

    private fun meet(a: Edge, b: Edge): Pair<Float, Float>? {
        val d = a.dx * b.dy - a.dy * b.dx
        if (abs(d) < 1e-4f) return null
        val t = ((b.x - a.x) * b.dy - (b.y - a.y) * b.dx) / d
        return a.x + a.dx * t to a.y + a.dy * t
    }

    /** @param left right 已知的书缝；为 null 的一侧自己找纸边 */
    private fun page(low: Look, rows: List<Row>, w: Int, h: Int, left: Cut?, right: Cut?): Page? {
        if (rows.size < 4) return null
        val slopes = rows.filter { it.len > it.h * 4 }.map { it.slope }.sorted()
        if (slopes.isEmpty()) return null
        val m = slopes[slopes.size / 2]
        val n = hypot(1f, m)
        val ux = 1 / n
        val uy = m / n
        fun u(x: Float, y: Float) = x * ux + y * uy
        fun v(x: Float, y: Float) = -x * uy + y * ux
        // 个别误认的框（桌上的东西）不参与定界；真正的字即使没算进来，也在纸边以内，不会被切掉
        fun bound(k: List<Pair<Float, Float>>, low: Boolean): Float {
            val s = if (low) k.sortedBy { it.first } else k.sortedByDescending { it.first }
            val all = s.sumOf { it.second.toDouble() }
            var t = 0.0
            for (p in s) { t += p.second; if (t > all * 0.02) return p.first }
            return s.last().first
        }
        val u0 = bound(rows.map { u(it.x0, it.y0) to it.len }, true)
        val u1 = bound(rows.map { u(it.x1, it.y1) to it.len }, false)
        // 最后一行常常很短，只占全文一点点：和正文挨着、又在版心里的就是正文，不能当杂物丢掉，
        // 否则它的下划线会被当成纸边，整行被裁没
        val tall = rows.map { it.h }.sorted()[rows.size / 2]
        fun more(at: Float, down: Boolean): Float {
            var e = at
            val sign = if (down) 1f else -1f
            val own = rows.filter { u(it.x0, it.y0) > u0 - tall * 2 && u(it.x1, it.y1) < u1 + tall * 2 && it.h in tall * 0.5f..tall * 2f }
            for (r in own.sortedBy { sign * v(it.cx, it.cy) }) {
                val far = v(r.cx, r.cy) + sign * r.h / 2
                if (sign * (far - e) > 0 && sign * (v(r.cx, r.cy) - e) < tall * 3.5f) e = far
            }
            return e
        }
        val v0 = more(bound(rows.map { v(it.cx, it.cy) - it.h / 2 to it.len }, true), false)
        val v1 = more(bound(rows.map { v(it.cx, it.cy) + it.h / 2 to it.len }, false), true)
        if (u1 - u0 < 20 || v1 - v0 < 20) return null

        /** 从文字边界向外（side: 0 上 1 右 2 下 3 左）一格一格挪，找第一条贯通的明暗分界 */
        fun search(side: Int): Edge {
            val flat = side % 2 == 0
            val from = when (side) { 0 -> v0; 1 -> u1; 2 -> v1; else -> u0 }
            val sign = if (side == 1 || side == 2) 1f else -1f
            // 沿边取样的范围；靠书缝那一头纸会翘起、变暗，留出一段不看
            val s0 = if (flat) u0 + (u1 - u0) * (if (left != null) 0.12f else 0f) else v0
            val s1 = if (flat) u1 - (u1 - u0) * (if (right != null) 0.12f else 0f) else v1
            val mid = (s0 + s1) / 2
            val span = s1 - s0
            fun px(s: Float, o: Float) = if (flat) s * ux - o * uy else o * ux - s * uy
            fun py(s: Float, o: Float) = if (flat) s * uy + o * ux else o * uy + s * ux
            val tilts = if (flat) 9 else 14
            val step = low.f.toFloat()
            val samples = 48
            // 每种倾斜单独往外走，记下得分
            var found: Edge? = null
            var foundAt = Float.MAX_VALUE
            var foundScore = 0f
            var last = 0f
            var o = 0f
            val limit = hypot(w.toFloat(), h.toFloat())
            while (o < limit) {
                var inside = 0
                var top = 0f
                var topK = 0f
                for (ti in -tilts..tilts) {
                    val k = ti * 0.0125f
                    var valid = 0
                    var hit = 0
                    var sum = 0
                    var ins = 0
                    for (i in 0 until samples) {
                        val s = s0 + span * (i + 0.5f) / samples
                        val oo = from + sign * o + k * (s - mid)
                        // 倾斜时有的点会跑回文字里，不算
                        if ((oo - from) * sign < 0) continue
                        if (low.index(px(s, oo), py(s, oo)) >= 0) ins++
                        val a1 = low.index(px(s, oo - sign * 3 * step), py(s, oo - sign * 3 * step))
                        val b1 = low.index(px(s, oo + sign * 3 * step), py(s, oo + sign * 3 * step))
                        val a2 = low.index(px(s, oo - sign * 5 * step), py(s, oo - sign * 5 * step))
                        val b2 = low.index(px(s, oo + sign * 5 * step), py(s, oo + sign * 5 * step))
                        if (a1 < 0 || b1 < 0 || a2 < 0 || b2 < 0) continue
                        valid++
                        val d = min(low.diff(a1, b1), low.diff(a2, b2))
                        if (d >= 10) hit++
                        sum += min(d, 40)
                    }
                    inside = max(inside, ins)
                    if (valid < samples * 0.45f || hit < valid * 0.62f) continue
                    val sc = sum.toFloat() / valid * hit / valid
                    if (sc > top) { top = sc; topK = k }
                }
                if (inside >= samples * 0.12f) last = o
                if (top > foundScore) {
                    val oo = from + sign * o
                    foundScore = top
                    foundAt = o
                    // 直线过 (mid, oo)，沿边方向 (1, topK)
                    val x = px(mid, oo)
                    val y = py(mid, oo)
                    val dx = px(mid + 1, oo + topK) - x
                    val dy = py(mid + 1, oo + topK) - y
                    found = Edge(x, y, dx, dy, true)
                }
                // 过了第一条分界就停，再往外是桌面
                if (found != null && o > foundAt + 8 * step) break
                if (inside == 0) break
                o += step
            }
            found?.let { return it }
            // 一直到画面边上都没有纸边：纸伸到画面外了，留到画面最边上
            val oo = from + sign * last
            val x = px(mid, oo)
            val y = py(mid, oo)
            return Edge(x, y, px(mid + 1, oo) - x, py(mid + 1, oo) - y, false)
        }

        fun edge(c: Cut) = Edge(c.a, h / 2f, c.b, 1f, true)
        val top = search(0)
        val bottom = search(2)
        val l = left?.let(::edge) ?: search(3)
        val r = right?.let(::edge) ?: search(1)
        val pts = listOf(meet(top, l), meet(top, r), meet(bottom, r), meet(bottom, l)).map { it ?: return null }
        val q = pts.map { NPoint(it.first / w, it.second / h) }
        trace?.invoke("页 上${top.real} 右${r.real} 下${bottom.real} 左${l.real} " + q.joinToString(" ") { "%.2f,%.2f".format(it.x, it.y) })
        if (q.any { it.x < -0.35f || it.x > 1.35f || it.y < -0.35f || it.y > 1.35f }) return null
        for (i in 0..3) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            if ((b.first - a.first) * (c.second - b.second) - (b.second - a.second) * (c.first - b.first) <= 0) return null
        }
        val width = (hypot(pts[1].first - pts[0].first, pts[1].second - pts[0].second) + hypot(pts[2].first - pts[3].first, pts[2].second - pts[3].second)) / 2
        // 外侧没有纸边，而且字一直排到画面边上：这页没拍全
        val near = w * 0.02f
        val off = when {
            left != null -> !r.real && rows.count { it.x1 > w - near } >= rows.size * 0.25f
            right != null -> !l.real && rows.count { it.x0 < near } >= rows.size * 0.25f
            else -> false
        }
        return Page(Quad(q[0], q[1], q[2], q[3]), width, off)
    }
}
