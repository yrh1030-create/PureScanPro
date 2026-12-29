package com.purescan.pro.utils

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 文档去底：把手机照片变成干净的白底扫描件。
 *
 *  1. 光照估计分两层：细的一层贴着装订凹槽、折痕这种很陡的阴影走，粗的一层代表整页纸有多亮；
 *     只有“比整页暗，但还不至于是黑色内容”的地方才按阴影除掉。
 *  2. 不留麻点：每个像素要保留，附近必须有真正的笔画；阴影里被放大的噪点没有笔画支撑，直接变白。
 *  3. 清边：从纸边往里连着的阴影、露出的旁页、订书钉、桌面黑角，只要不碰到文字和印章就擦掉。
 *  4. 红章、蓝黑签字按颜色单独处理，不当作阴影。
 */
object DocumentCleaner {

    enum class Mode { COLOR, BW }

    private const val WORK = 1000

    /** @param trimEdges 照片才需要清边；由文件直接生成的页面，贴边的内容就是正文 */
    fun clean(img: PageFlattener.Image, mode: Mode, trimEdges: Boolean = true): PageFlattener.Image {
        val w = img.w
        val h = img.h
        val f = max(1, (max(w, h) / WORK.toFloat()).roundToInt())
        val small = PageFlattener.shrink(img, f)
        val sw = small.w
        val sh = small.h
        val light = Light.estimate(small)
        val hard = BooleanArray(sw * sh)
        val wipe = if (trimEdges) marginMask(small, light, hard) else hard

        val rad = max(1, f / 2)
        val pad = rad * 3 + 2
        val grain = measureGrain(img, light, sw, sh, f, rad)
        val solid = strokeMask(small, light, grain)
        val gain = evenInk(small, light, solid)

        val curve = IntArray(256) { v ->
            when {
                v >= 232 -> 255
                v <= 75 -> (v * 0.45f).roundToInt()
                else -> (34 + ((v - 75) / 157f).pow(1.7f) * 221).roundToInt().coerceIn(0, 255)
            }
        }
        val out = IntArray(w * h)
        // 分成横条，几个线程各做各的：中间数据只占一小条的内存。上下多算几行，接缝处才看不出来
        val band = 96
        PixelOps.parallelRows((h + band - 1) / band, 1) { bi ->
            val y0 = bi * band
            val y1 = min(h, y0 + band)
            val a = max(0, y0 - pad)
            val bh = min(h, y1 + pad) - a
            val rgb = IntArray(w * bh)
            val lum = IntArray(w * bh)
            val chroma = IntArray(w * bh)
            normalize(img, light, sw, sh, f, a, bh, rgb, lum, chroma)
            // 平滑后的明度 / 色度：单个噪点会被周围的白纸冲淡，笔画不会
            val sl = PixelOps.boxBlur(PixelOps.boxBlur(lum, w, bh, rad), w, bh, rad)
            val sc = PixelOps.boxBlur(PixelOps.boxBlur(chroma, w, bh, rad), w, bh, rad)
            val support = PixelOps.minFilter(sl, w, bh, rad + 1)
            for (y in y0 until y1) for (x in 0 until w) {
                val p = (y - a) * w + x
                val o = y * w + x
                val k = min(sh - 1, y / f) * sw + min(sw - 1, x / f)
                val colored = sc[p] >= 26 && chroma[p] >= 20 && sl[p] < 238
                if (hard[k] || (wipe[k] || !solid[k]) && !colored) { out[o] = PixelOps.gray(255); continue }
                // 离纸面亮度多远才算笔画：看这张照片的颗粒有多重，阴影里颗粒被放大，标准也跟着放宽
                val ink = ((grain.limit(light, k) - support[p]) / 12f).coerceIn(0f, 1f)
                out[o] = when {
                    mode == Mode.BW -> PixelOps.gray(if (ink > 0.4f && 255 - (255 - lum[p]) * gain[k] < 180) 0 else 255)
                    colored -> {
                        val c = rgb[p]
                        val l = lum[p]
                        fun boost(v: Int) = PixelOps.clamp(((l + (v - l) * 1.35f) * 0.95f).roundToInt())
                        PixelOps.argb(boost(PixelOps.red(c)), boost(PixelOps.green(c)), boost(PixelOps.blue(c)))
                    }
                    ink == 0f -> PixelOps.gray(255)
                    // 笔画内部用轻微平滑过的值，去掉高感光噪点造成的毛边
                    else -> PixelOps.gray(255 - min(255f, (255 - curve[(lum[p] * 3 + sl[p]) / 4]) * ink * gain[k]).roundToInt())
                }
            }
        }
        return PageFlattener.Image(out, w, h)
    }

    /** 除掉光照：从第 y0 行起 bh 行，结果写入 rgb、lum（明度）、chroma（色度，用来认红章、蓝字） */
    private fun normalize(
        img: PageFlattener.Image, light: Light, sw: Int, sh: Int, f: Int, y0: Int, bh: Int,
        rgb: IntArray, lum: IntArray, chroma: IntArray,
    ) {
        val w = img.w
        for (yy in 0 until bh) {
            val y = y0 + yy
            val fy = ((y + 0.5f) / f - 0.5f).coerceIn(0f, sh - 1.001f)
            val j = fy.toInt()
            val ay = fy - j
            // 先把这一行上下两排的光照插好，再横向走
            var lastI = -1
            var r0 = 0f; var r1 = 0f; var g0 = 0f; var g1 = 0f; var b0 = 0f; var b1 = 0f
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / f - 0.5f).coerceIn(0f, sw - 1.001f)
                val i = fx.toInt()
                if (i != lastI) {
                    lastI = i
                    val k = j * sw + i
                    fun v(m: FloatArray, o: Int) = m[o] + (m[o + sw] - m[o]) * ay
                    val s0 = v(light.shade, k)
                    val s1 = v(light.shade, k + 1)
                    r0 = 255f / (s0 * v(light.tintR, k)); r1 = 255f / (s1 * v(light.tintR, k + 1))
                    g0 = 255f / (s0 * v(light.tintG, k)); g1 = 255f / (s1 * v(light.tintG, k + 1))
                    b0 = 255f / (s0 * v(light.tintB, k)); b1 = 255f / (s1 * v(light.tintB, k + 1))
                }
                val ax = fx - i
                val c = img.px[y * w + x]
                val r = min(255, (PixelOps.red(c) * (r0 + (r1 - r0) * ax)).toInt())
                val g = min(255, (PixelOps.green(c) * (g0 + (g1 - g0) * ax)).toInt())
                val b = min(255, (PixelOps.blue(c) * (b0 + (b1 - b0) * ax)).toInt())
                val p = yy * w + x
                rgb[p] = PixelOps.argb(r, g, b)
                lum[p] = (77 * r + 150 * g + 29 * b) shr 8
                chroma[p] = max(r, max(g, b)) - min(r, min(g, b))
            }
        }
    }

    /** 空白纸面平滑之后的亮度和颗粒（标准差） */
    private class Grain(val white: Float, val sigma: Float) {
        fun boost(light: Light, k: Int) = (light.paper[k] / light.shade[k]).coerceIn(1f, 2.5f)
        /** 比这更暗才可能是笔画 */
        fun limit(light: Light, k: Int) = min(234f, white - sigma * 4f * boost(light, k) - 5f)
    }

    /** 抽 12 条横带，切成小块，最均匀的那些就是空白纸面 */
    private fun measureGrain(img: PageFlattener.Image, light: Light, sw: Int, sh: Int, f: Int, rad: Int): Grain {
        val w = img.w
        val rows = 32
        val pad = rad * 2
        val bh = rows + 2 * pad
        if (img.h < bh * 2 || w < 64) return Grain(250f, 2f)
        val blocks = ArrayList<FloatArray>()
        for (n in 0 until 12) {
            val y0 = ((img.h - bh) * (n + 0.5f) / 12).toInt()
            val rgb = IntArray(w * bh)
            val lum = IntArray(w * bh)
            normalize(img, light, sw, sh, f, y0, bh, rgb, lum, IntArray(w * bh))
            val sl = PixelOps.boxBlur(PixelOps.boxBlur(lum, w, bh, rad), w, bh, rad)
            for (bx in 0 until w / rows) {
                var s = 0.0
                var s2 = 0.0
                for (y in pad until pad + rows) for (x in bx * rows until (bx + 1) * rows) {
                    val v = sl[y * w + x].toDouble()
                    s += v
                    s2 += v * v
                }
                val m = s / (rows * rows)
                if (m > 200) blocks += floatArrayOf(m.toFloat(), kotlin.math.sqrt(max(0.0, s2 / (rows * rows) - m * m)).toFloat())
            }
        }
        if (blocks.size < 10) return Grain(245f, 4f)
        val flat = blocks.sortedBy { it[1] }.take(blocks.size / 3)
        return Grain(flat.map { it[0] }.sorted()[flat.size / 2], flat.map { it[1] }.sorted()[flat.size * 3 / 4].coerceIn(0.8f, 9f))
    }

    /**
     * 哪些地方是真笔画（小图坐标）。细笔画本来就淡，单看深浅和纸面脏点、阴影里的颗粒分不开；
     * 但它总连着同一个字的深笔画。所以淡的部分要么和足够深的部分连在一起，要么本身是一条长线，要么就在文字旁边，才留下。
     */
    private fun strokeMask(img: PageFlattener.Image, light: Light, grain: Grain): BooleanArray {
        val w = img.w
        val h = img.h
        val n = w * h
        val norm = IntArray(n) { val c = img.px[it]; min(255, (PixelOps.lumOf(c) * 255f / light.shade[it]).toInt()) }
        val labels = IntArray(n)
        val comps = HandwritingRemovalUtils.labelComponents(BooleanArray(n) { norm[it] < grain.limit(light, it) + 3f }, w, h, labels)
        val strong = IntArray(comps.size)
        val medium = IntArray(comps.size)
        for (i in 0 until n) {
            val c = labels[i] - 1
            if (c < 0) continue
            val depth = grain.limit(light, i) - norm[i]
            if (depth > 42f * grain.boost(light, i)) strong[c]++
            if (depth > 18f) medium[c]++
        }
        val keep = BooleanArray(comps.size) {
            val long = max(comps[it].width, comps[it].height)
            val thin = min(comps[it].width, comps[it].height)
            strong[it] >= 2 && strong[it] * 12 >= comps[it].count || long > 60 && thin < 12 && medium[it] > long / 2
        }
        val sure = BooleanArray(n) { labels[it] > 0 && keep[labels[it] - 1] }
        // 宁可留个脏点也不能丢字：单独的“一”、句号、逗号可能整个都很淡，只要在文字旁边（约一个字的距离）就留下
        val nearText = PixelOps.dilate(BooleanArray(n) { sure[it] && comps[labels[it] - 1].count >= 12 }, w, h, 12)
        for (i in 0 until n) if (!sure[i] && labels[i] > 0 && nearText[i]) keep[labels[i] - 1] = true
        return PixelOps.dilate(BooleanArray(n) { labels[it] > 0 && keep[labels[it] - 1] }, w, h, 1)
    }

    /**
     * 同一页上有的地方字黑、有的地方字发灰（那里离镜头远、有点虚，或者反光）：把发灰的地方补到和整页差不多深。
     * 只看一大片（约三厘米）的平均深浅，所以加粗的标题、个别浅字仍然看得出差别。
     */
    private fun evenInk(img: PageFlattener.Image, light: Light, solid: BooleanArray): FloatArray {
        val w = img.w
        val h = img.h
        val q = 40
        val cw = (w + q - 1) / q
        val ch = (h + q - 1) / q
        val depth = FloatArray(cw * ch)
        val hist = IntArray(256)
        for (j in 0 until ch) for (i in 0 until cw) {
            hist.fill(0)
            var n = 0
            for (y in j * q until min(h, j * q + q)) for (x in i * q until min(w, i * q + q)) {
                val k = y * w + x
                if (!solid[k]) continue
                val c = img.px[k]
                if (max(PixelOps.red(c), max(PixelOps.green(c), PixelOps.blue(c))) - min(PixelOps.red(c), min(PixelOps.green(c), PixelOps.blue(c))) > 60) continue
                val v = 255 - min(255, (PixelOps.lumOf(c) * 255f / light.shade[k]).toInt())
                if (v > 14) { hist[v]++; n++ }
            }
            if (n < 60) continue
            var left = n / 5
            for (v in 255 downTo 0) { left -= hist[v]; if (left <= 0) { depth[j * cw + i] = v.toFloat(); break } }
        }
        val known = depth.filter { it > 0f }.sorted()
        if (known.size < 6) return FloatArray(w * h) { 1f }
        val usual = known[known.size * 6 / 10]
        val soft = FloatArray(cw * ch) { k ->
            var s = 0f
            var n = 0f
            for (dj in -1..1) for (di in -1..1) {
                val i = k % cw + di
                val j = k / cw + dj
                if (i < 0 || j < 0 || i >= cw || j >= ch) continue
                val d = depth[j * cw + i]
                if (d > 0f) { val wt = if (di == 0 && dj == 0) 2f else 1f; s += d * wt; n += wt }
            }
            if (n == 0f) 1f else (usual / (s / n)).coerceIn(1f, 1.7f)
        }
        return FloatArray(w * h) { k ->
            val fx = (((k % w) + 0.5f) / q - 0.5f).coerceIn(0f, cw - 1.001f)
            val fy = (((k / w) + 0.5f) / q - 0.5f).coerceIn(0f, ch - 1.001f)
            val i = fx.toInt()
            val j = fy.toInt()
            val i1 = min(cw - 1, i + 1)
            val j1 = min(ch - 1, j + 1)
            val a = soft[j * cw + i] + (soft[j * cw + i1] - soft[j * cw + i]) * (fx - i)
            val b = soft[j1 * cw + i] + (soft[j1 * cw + i1] - soft[j1 * cw + i]) * (fx - i)
            a + (b - a) * (fy - j)
        }
    }

    // ------------------------------------------------------------------
    // 光照
    // ------------------------------------------------------------------

    internal class Light(
        /** 纸面亮度（含细窄阴影） */
        val shade: FloatArray,
        /** 整页纸的大致亮度 */
        val paper: FloatArray,
        val tintR: FloatArray, val tintG: FloatArray, val tintB: FloatArray,
    ) {
        companion object {
            fun estimate(img: PageFlattener.Image): Light {
                val w = img.w
                val h = img.h
                val n = w * h
                // 最亮通道：红章、蓝字在这里几乎和纸一样亮，不会被当成阴影
                val top = IntArray(n) { val c = img.px[it]; max(PixelOps.red(c), max(PixelOps.green(c), PixelOps.blue(c))) }
                // 闭运算抹掉比 11 像素（约 2.3 毫米）细的笔画，留下的就是纸面明暗
                val pre = PixelOps.boxBlur(top, w, h, 1)
                val fine = PixelOps.boxBlur(PixelOps.minFilter(PixelOps.maxFilter(pre, w, h, 5), w, h, 5), w, h, 3)
                // 粗的一层在 1/5 尺寸上算
                val q = 5
                val coarse = coarseMax(pre, w, h, q, 9)
                val shade = FloatArray(n)
                for (i in 0 until n) {
                    // 暗到不足纸面四成的是黑色内容（填充的表头、照片），不能当阴影洗白
                    shade[i] = max(fine[i].toFloat(), coarse[i] * 0.40f).coerceAtLeast(24f)
                }
                fun tint(ch: (Int) -> Int): FloatArray {
                    val c = coarseMax(PixelOps.boxBlur(IntArray(n) { ch(img.px[it]) }, w, h, 1), w, h, q, 9)
                    return FloatArray(n) { (c[it] / coarse[it]).coerceIn(0.6f, 1f) }
                }
                return Light(shade, coarse, tint { PixelOps.red(it) }, tint { PixelOps.green(it) }, tint { PixelOps.blue(it) })
            }

            private fun coarseMax(v: IntArray, w: Int, h: Int, q: Int, r: Int): FloatArray {
                val cw = max(2, (w + q - 1) / q)
                val ch = max(2, (h + q - 1) / q)
                val s = IntArray(cw * ch)
                for (y in 0 until ch) for (x in 0 until cw) {
                    var sum = 0
                    var n = 0
                    for (j in y * q until min(h, y * q + q)) for (i in x * q until min(w, x * q + q)) { sum += v[j * w + i]; n++ }
                    s[y * cw + x] = if (n == 0) 255 else sum / n
                }
                val m = PixelOps.boxBlur(PixelOps.boxBlur(PixelOps.maxFilter(s, cw, ch, r), cw, ch, r / 2), cw, ch, r / 2)
                return FloatArray(w * h) { k ->
                    val fx = (((k % w) + 0.5f) / q - 0.5f).coerceIn(0f, cw - 1.001f)
                    val fy = (((k / w) + 0.5f) / q - 0.5f).coerceIn(0f, ch - 1.001f)
                    val i = fx.toInt()
                    val j = fy.toInt()
                    val a = m[j * cw + i] + (m[j * cw + i + 1] - m[j * cw + i]) * (fx - i)
                    val b = m[(j + 1) * cw + i] + (m[(j + 1) * cw + i + 1] - m[(j + 1) * cw + i]) * (fx - i)
                    (a + (b - a) * (fy - j)).coerceAtLeast(30f)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 清边
    // ------------------------------------------------------------------

    /**
     * 可以整块擦白的边缘区域（小图坐标）；彩色印章由调用方另外保护。
     * @param hard 写入确定不是纸的地方（桌面、手指、旁边的东西），连颜色一起擦掉
     */
    private fun marginMask(img: PageFlattener.Image, light: Light, hard: BooleanArray): BooleanArray {
        val w = img.w
        val h = img.h
        val n = w * h
        val norm = IntArray(n) { val c = img.px[it]; min(255, (PixelOps.lumOf(c) * 255f / light.shade[it]).toInt()) }
        val soft = PixelOps.boxBlur(norm, w, h, 1)
        val outside = SideTrim.outside(img)
        val seen = outside?.let { o -> BooleanArray(n) { o.at(it % w, it / w) } }
        // 手指、桌面先摘出去：它们和旁边的字连成一片时，字会被一起擦掉
        val near = seen?.let { PixelOps.dilate(it, w, h, 5) }
        val ink = BooleanArray(n) { soft[it] < 185 && near?.get(it) != true }

        // 文字块：横向或纵向能连成一串的小笔画。边缘的长竖线、订书钉连不成行
        val text = BooleanArray(n)
        val labels = IntArray(n)
        val linked = PixelOps.dilate(ink, w, h, 4)
        val comps = HandwritingRemovalUtils.labelComponents(linked, w, h, labels)
        val keep = BooleanArray(comps.size)
        val inkCount = IntArray(comps.size)
        for (i in 0 until n) if (ink[i] && labels[i] > 0) inkCount[labels[i] - 1]++
        // 正常一行字的高度：取大多数字块的中位数
        val hs = comps.filter { it.width > it.height * 1.6f && it.height in 12..90 }.map { it.height }.sorted()
        val line = if (hs.isEmpty()) 26 else hs[hs.size / 2]
        comps.forEachIndexed { i, c ->
            val touches = c.minX <= 2 || c.minY <= 2 || c.maxX >= w - 3 || c.maxY >= h - 3
            val density = inkCount[i].toFloat() / (c.width * c.height)
            keep[i] = when {
                c.width >= line * 1.8f && c.height <= line * 2.2f && density in 0.06f..0.75f -> !touches || c.width > line * 4
                c.width > w * 0.35f && c.height > h * 0.05f -> true // 表格、整段连在一起的文字
                // 表格的一条竖线连着一整列字，或者几行挨得近的字；只在最外侧的不算，那多半是旁边一页
                c.width >= line * 1.8f && c.height > line * 2.2f && density in 0.02f..0.6f &&
                    c.maxX > w * 0.12f && c.minX < w * 0.88f -> !touches
                // 单个字、页码
                // 页边的手写批注、签字：成团而不是细长一条，也不贴着纸边
                c.width >= line * 0.8f && c.height >= line * 0.8f && density in 0.05f..0.6f &&
                    max(c.width, c.height) < min(c.width, c.height) * 5 -> !touches
                c.width in (line / 2)..(line * 2) && c.height in (line * 2 / 3)..(line * 3 / 2) && density > 0.10f -> !touches
                else -> false
            }
        }
        // 和已认出的文字在同一行、紧挨着的，也是这一行的字。阴影里的字又黑又密，单看会被当成脏东西，一擦就缺几个字
        repeat(3) {
            comps.forEachIndexed { i, c ->
                if (keep[i] || c.height > line * 2.2f || c.height < line * 0.4f || c.width > w / 3) return@forEachIndexed
                // 行首、行尾单独的逗号句号：个头小，落在行的下沿，旁边哪怕只有一两个字也算
                val dot = c.height < line * 0.9f && c.width < line * 1.2f
                keep[i] = comps.indices.any { k ->
                    val o = comps[k]
                    if (!keep[k] || k == i || o.height > line * 2.2f) return@any false
                    val overlap = min(o.maxY + (if (dot) line * 0.3f else 0f), c.maxY.toFloat()) - max(o.minY, c.minY)
                    val apart = max(o.minX - c.maxX, c.minX - o.maxX)
                    overlap > min(o.height, c.height) * 0.6f &&
                        (o.width >= line * 1.8f && apart < line * 3 || dot && o.width >= line * 1.2f && apart < line * 1.5f)
                }
            }
        }
        for (i in 0 until n) if (labels[i] > 0 && keep[labels[i] - 1]) text[i] = true
        val guard = PixelOps.dilate(text, w, h, 7)
        // 印章整块保护：章上的小字、编号颜色淡，单看一个像素像阴影
        val rim = BooleanArray(n)
        val stamp = stampMask(img, light, rim)
        for (i in 0 until n) if (stamp[i]) guard[i] = true

        // 从四边往里，沿着“比纸暗”的区域蔓延；遇到文字停下
        val dark = PixelOps.dilate(BooleanArray(n) { light.shade[it] < light.paper[it] * 0.93f || soft[it] < 185 }, w, h, 2)
        val wipe = BooleanArray(n)
        val stack = IntArray(n)
        var sp = 0
        // 最多清到页宽 / 页高的 16%，正文区的折痕阴影交给光照处理
        val mx = (w * 0.16f).toInt()
        val my = (h * 0.16f).toInt()
        fun push(i: Int) {
            val x = i % w
            val y = i / w
            if (wipe[i] || !dark[i] || guard[i]) return
            if (x in mx until w - mx && y in my until h - my) return
            wipe[i] = true
            stack[sp++] = i
        }
        for (x in 0 until w) for (d in 0..2) { push(d * w + x); push((h - 1 - d) * w + x) }
        for (y in 0 until h) for (d in 0..2) { push(y * w + d); push(y * w + w - 1 - d) }
        while (sp > 0) {
            val i = stack[--sp]
            val x = i % w
            val y = i / w
            if (x > 0) push(i - 1)
            if (x < w - 1) push(i + 1)
            if (y > 0) push(i - w)
            if (y < h - 1) push(i + w)
        }
        // 阴影和纸边之间夹着的一窄条、阴影里漏下的小块一并清掉
        val grown = PixelOps.dilate(wipe, w, h, 5)
        for (i in 0 until n) wipe[i] = grown[i] && !guard[i]
        fillBetween(wipe, guard, w, h, mx)
        // 贴边的细长黑线（纸边、桌面缝）
        val fuzz = 6
        comps.forEachIndexed { ci, c ->
            if (keep[ci]) return@forEachIndexed
            val nearSide = c.maxX < w * 0.06f || c.minX > w * 0.94f || c.maxY < h * 0.04f || c.minY > h * 0.96f
            // 贴着纸边的零星碎点
            val crumb = max(c.width, c.height) < line * 0.6f &&
                (c.maxX < w * 0.025f || c.minX > w * 0.975f || c.maxY < h * 0.02f || c.minY > h * 0.98f)
            val slim = max(c.width, c.height) > min(c.width, c.height) * 5
            if (crumb || nearSide && slim) for (y in max(0, c.minY - fuzz)..min(h - 1, c.maxY + fuzz)) for (x in max(0, c.minX - fuzz)..min(w - 1, c.maxX + fuzz)) {
                if (!guard[y * w + x]) wipe[y * w + x] = true
            }
        }
        if (seen != null) {
            for (right in listOf(false, true)) {
                // 纸边以外整条都不要，哪怕那里是白的、只有零碎的点
                val d = outside!!.margin(right) ?: continue
                // 里面有好几处字：那就不是页边，宁可留着
                val words = comps.indices.count { k ->
                    val c = comps[k]
                    val at = d[min(outside.ch - 1, (c.minY + c.maxY) / 2 / SideTrim.CELL)]
                    keep[k] && if (right) c.minX > w - 1 - at else c.maxX < at
                }
                if (words > 3) continue
                for (y in 0 until h) for (e in 0 until min(w / 3, d[min(outside.ch - 1, y / SideTrim.CELL)])) {
                    val k = y * w + if (right) w - 1 - e else e
                    if (!text[k]) seen[k] = true
                }
            }
            val grown = PixelOps.dilate(seen, w, h, 11)
            for (i in 0 until n) if (grown[i] && !text[i]) hard[i] = true
        }
        for (i in 0 until n) if (rim[i]) hard[i] = true
        return wipe
    }

    /** 左右两侧：已清区域外侧到纸边之间没有文字的话，也一起清掉（那是露出来的旁边一页） */
    private fun fillBetween(wipe: BooleanArray, guard: BooleanArray, w: Int, h: Int, mx: Int) {
        for (y in 0 until h) {
            val row = y * w
            for (right in listOf(false, true)) {
                var last = -1
                for (d in 0 until mx) {
                    val x = if (right) w - 1 - d else d
                    if (guard[row + x]) break
                    if (wipe[row + x]) last = d
                }
                for (d in 0..last) wipe[row + if (right) w - 1 - d else d] = true
            }
        }
    }

    /** @param rim 写入紧贴图边的彩色细条：那是没裁净的桌面，不是印章 */
    private fun stampMask(img: PageFlattener.Image, light: Light, rim: BooleanArray): BooleanArray {
        val w = img.w
        val h = img.h
        val chroma = IntArray(w * h) {
            val c = img.px[it]
            val s = light.shade[it] / 255f
            val r = PixelOps.red(c) / (s * light.tintR[it])
            val g = PixelOps.green(c) / (s * light.tintG[it])
            val b = PixelOps.blue(c) / (s * light.tintB[it])
            (min(255f, max(r, max(g, b))) - min(r, min(g, b))).toInt().coerceIn(0, 255)
        }
        val soft = PixelOps.boxBlur(chroma, w, h, 1)
        val mask = BooleanArray(w * h) { soft[it] >= 48 }
        val labels = IntArray(w * h)
        val comps = HandwritingRemovalUtils.labelComponents(mask, w, h, labels)
        val bx = w * 3 / 100
        val by = h * 3 / 100
        val edge = BooleanArray(comps.size) { val c = comps[it]; c.maxX < bx || c.minX > w - bx || c.maxY < by || c.minY > h - by }
        // 边上一整块实心的颜色是桌上的东西；骑缝章、签字都是线条，中间有很多白
        for (k in comps.indices) {
            val c = comps[k]
            val side = c.maxX < w * 0.12f || c.minX > w * 0.88f
            if (side && c.count > w * h * 0.0012f && c.count > c.width * c.height * 0.72f && c.width > w * 0.02f) edge[k] = true
        }
        for (i in mask.indices) if (mask[i]) {
            val c = labels[i] - 1
            if (edge[c]) rim[i] = true
            if (edge[c] || comps[c].count < 30) mask[i] = false
        }
        val wide = PixelOps.dilate(rim, w, h, 4)
        for (i in rim.indices) rim[i] = wide[i]
        return PixelOps.dilate(mask, w, h, 16)
    }
}
