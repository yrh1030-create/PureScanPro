package com.purescan.pro.utils

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 离线文字识别：PP-OCRv6 small（检测 + 识别两个模型），用 ONNX Runtime 在手机上运行，不联网、不依赖谷歌服务。
 * 流程：找出每一行字的位置（可以是斜的）-> 逐行摆正、识别 -> 判断整页方向 -> 按版面归并成段落。
 */
class OcrEngine(private val asset: (String) -> ByteArray) {

    /** 识别出的一行；四角为原图像素坐标 */
    class Line(
        val text: String,
        val score: Float,
        val box: Box,
        /** 印章里的字：不算正文，起标题、分段时要避开 */
        val stamp: Boolean = false,
    )

    /** 旋转矩形：中心、沿文字方向的长、字高、方向（弧度） */
    class Box(val cx: Float, val cy: Float, val w: Float, val h: Float, val angle: Float) {
        private val dx = abs(cos(angle)) * w / 2 + abs(sin(angle)) * h / 2
        private val dy = abs(sin(angle)) * w / 2 + abs(cos(angle)) * h / 2
        val left get() = cx - dx
        val right get() = cx + dx
        val top get() = cy - dy
        val bottom get() = cy + dy
    }

    /** @param turn 整页要顺时针转多少度才是正的（0/90/180/270） */
    class Result(val lines: List<Line>, val turn: Int)

    private var det: OrtSession? = null
    /** 找字的模型分页时也要用，单独一把锁，不必等正在识别的那一页认完 */
    private val detLock = Any()
    private var rec: OrtSession? = null
    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    private val dict: List<String> by lazy { String(asset("ocr_dict.txt"), Charsets.UTF_8).split('\n') }

    private fun open(name: String, threads: Int): OrtSession = OrtEnvironment.getEnvironment().createSession(
        asset(name),
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
    )

    /** 释放模型占用的内存，下次用到会重新加载 */
    @Synchronized
    fun release() {
        synchronized(detLock) {
            runCatching { det?.close() }
            det = null
        }
        runCatching { rec?.close() }
        rec = null
    }

    @Synchronized
    fun recognize(img: PageFlattener.Image): Result {
        giveWay()
        val reds = img.px.count { isRed(it) }
        // 有红章：先把红色去掉再认，盖在章下面的黑字才不会认错；红色的字（红头、印章）另外认
        val plain = if (reds > img.px.size / 2000) withoutRed(img) else img
        // 印章擦不干净会留下残影，笔画基本是红色的框不算正文
        val boxes = detect(plain).filter { plain === img || darkShare(plain, it) > 0.04f || redShare(img, it) <= 0.7f }
        val redBoxes = if (plain !== img) detect(img).filter { b -> redShare(img, b) > 0.7f && boxes.none { covers(it, b) } } else emptyList()
        if (boxes.isEmpty() && redBoxes.isEmpty()) return Result(emptyList(), 0)
        val turn = if (boxes.isEmpty()) pageTurn(img, redBoxes) else pageTurn(plain, boxes)
        if (turn != 0) return Result(emptyList(), turn)
        val body = readAll(plain, boxes, 0.5f) { false }
        val red = readAll(img, redBoxes, 0.7f) { inStamp(img, it) }
        return Result(body + red, 0)
    }

    private fun readAll(img: PageFlattener.Image, boxes: List<Box>, minScore: Float, stamp: (Box) -> Boolean): List<Line> {
        if (boxes.isEmpty()) return emptyList()
        if (rec == null) rec = open("ocr_rec.onnx", 1)
        val out = arrayOfNulls<Line>(boxes.size)
        val next = AtomicInteger(0)
        fun work() {
            while (true) {
                val i = next.getAndIncrement()
                if (i >= boxes.size) return
                giveWay()
                val (t, s) = read(crop(img, boxes[i], 0f))
                if (t.isNotBlank() && s >= minScore) out[i] = Line(t.trim(), s, boxes[i], stamp(boxes[i]))
            }
        }
        PixelOps.parallelTasks(*Array(min(cores, boxes.size)) { { work() } })
        return out.filterNotNull()
    }

    /** 用户还在拍、有页面等着出图时，识字先停一停，把处理器让出来（最多等 8 秒） */
    private fun giveWay() {
        var waited = 0
        while (waited < 8000 && yieldWhile()) {
            Thread.sleep(40)
            waited += 40
        }
    }

    private fun isRed(c: Int) = PixelOps.red(c) - max(PixelOps.green(c), PixelOps.blue(c)) > 40

    private fun withoutRed(img: PageFlattener.Image) = PageFlattener.Image(
        IntArray(img.px.size) { val c = img.px[it]; if (PixelOps.red(c) - max(PixelOps.green(c), PixelOps.blue(c)) > 20) PixelOps.gray(min(255, PixelOps.red(c) * 5 / 4)) else c }, img.w, img.h
    )

    /** 框里的笔画有多少是红的 */
    private fun redShare(img: PageFlattener.Image, b: Box): Float {
        var red = 0
        var ink = 0
        for (y in max(0, b.top.toInt())..min(img.h - 1, b.bottom.toInt())) for (x in max(0, b.left.toInt())..min(img.w - 1, b.right.toInt())) {
            val c = img.px[y * img.w + x]
            if (isRed(c)) { red++; ink++ } else if (PixelOps.lumOf(c) < 150) ink++
        }
        return if (ink == 0) 0f else red.toFloat() / ink
    }

    /** 框里够黑的点占多大面积 */
    private fun darkShare(img: PageFlattener.Image, b: Box): Float {
        var dark = 0
        var all = 0
        for (y in max(0, b.top.toInt())..min(img.h - 1, b.bottom.toInt())) for (x in max(0, b.left.toInt())..min(img.w - 1, b.right.toInt())) {
            if (PixelOps.lumOf(img.px[y * img.w + x]) < 110) dark++
            all++
        }
        return if (all == 0) 0f else dark.toFloat() / all
    }

    /** 印章里的字，周围紧挨着章的边框、五角星；红头标题四周是空的 */
    private fun inStamp(img: PageFlattener.Image, b: Box): Boolean {
        if (abs(b.angle) > 0.12f || b.h > b.w) return true
        val m = b.h * 0.7f
        var inside = 0
        var around = 0
        for (y in max(0, (b.top - m).toInt())..min(img.h - 1, (b.bottom + m).toInt())) {
            for (x in max(0, (b.left - m).toInt())..min(img.w - 1, (b.right + m).toInt())) {
                if (!isRed(img.px[y * img.w + x])) continue
                if (x in b.left.toInt()..b.right.toInt() && y in b.top.toInt()..b.bottom.toInt()) inside++ else around++
            }
        }
        return around > inside * 0.12f
    }

    private fun covers(a: Box, b: Box) = b.cx in a.left..a.right && b.cy in a.top..a.bottom

    // ------------------------------------------------------------------
    // 找字
    // ------------------------------------------------------------------

    /** 只找文字行的位置，不识别 */
    fun findLines(img: PageFlattener.Image, side: Float): List<Box> = detect(img, side)

    private fun detect(img: PageFlattener.Image, limit: Float = 1280f): List<Box> {
        val k = min(1f, limit / max(img.w, img.h))
        val w = max(32, (img.w * k / 32).roundToInt() * 32)
        val h = max(32, (img.h * k / 32).roundToInt() * 32)
        val small = PageFlattener.resize(img, w, h)
        val x = FloatArray(3 * w * h)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (i in small.px.indices) {
            val c = small.px[i]
            // 模型按 蓝、绿、红 的顺序训练
            x[i] = (PixelOps.blue(c) / 255f - mean[0]) / std[0]
            x[w * h + i] = (PixelOps.green(c) / 255f - mean[1]) / std[1]
            x[2 * w * h + i] = (PixelOps.red(c) / 255f - mean[2]) / std[2]
        }
        val env = OrtEnvironment.getEnvironment()
        val map = FloatArray(w * h)
        synchronized(detLock) {
            val s = det ?: open("ocr_det.onnx", cores).also { det = it }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
                s.run(mapOf(s.inputNames.first() to t)).use { r -> (r[0] as OnnxTensor).floatBuffer.get(map) }
            }
        }
        val mask = BooleanArray(w * h) { map[it] > 0.2f }
        val labels = IntArray(w * h)
        val comps = HandwritingRemovalUtils.labelComponents(mask, w, h, labels)
        val sx = img.w.toFloat() / w
        val sy = img.h.toFloat() / h
        val out = ArrayList<Box>()
        comps.forEachIndexed { ci, c ->
            if (c.count < 12 || min(c.width, c.height) < 3) return@forEachIndexed
            var sum = 0f
            // 每行只取两端的点求外形，足够得到旋转矩形
            val pts = ArrayList<FloatArray>()
            for (y in c.minY..c.maxY) {
                var a = -1
                var b = -1
                for (xx in c.minX..c.maxX) if (labels[y * w + xx] == ci + 1) {
                    sum += map[y * w + xx]
                    if (a < 0) a = xx
                    b = xx
                }
                if (a >= 0) {
                    pts += floatArrayOf(a * sx, y * sy)
                    pts += floatArrayOf((b + 1) * sx, y * sy)
                    pts += floatArrayOf(a * sx, (y + 1) * sy)
                    pts += floatArrayOf((b + 1) * sx, (y + 1) * sy)
                }
            }
            if (sum / c.count < 0.45f) return@forEachIndexed
            val r = minAreaRect(pts) ?: return@forEachIndexed
            // 检测出的是字的核心区，按面积与周长向外扩
            val grow = r.w * r.h * 1.4f / (2 * (r.w + r.h))
            out += Box(r.cx, r.cy, r.w + 2 * grow, r.h + 2 * grow, r.angle)
        }
        return out.sortedWith(compareBy({ it.cy }, { it.cx }))
    }

    private fun hull(pts: List<FloatArray>): List<FloatArray> {
        val p = pts.sortedWith(compareBy({ it[0] }, { it[1] }))
        fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        fun half(seq: List<FloatArray>): ArrayList<FloatArray> {
            val h = ArrayList<FloatArray>()
            for (q in seq) {
                while (h.size >= 2 && cross(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1)
                h += q
            }
            h.removeAt(h.size - 1)
            return h
        }
        return half(p) + half(p.asReversed())
    }

    private fun minAreaRect(pts: List<FloatArray>): Box? {
        val h = hull(pts)
        if (h.size < 3) return null
        var best: Box? = null
        var area = Float.MAX_VALUE
        for (i in h.indices) {
            val a = h[i]
            val b = h[(i + 1) % h.size]
            val len = hypot(b[0] - a[0], b[1] - a[1])
            if (len < 1e-3f) continue
            val ux = (b[0] - a[0]) / len
            val uy = (b[1] - a[1]) / len
            var s0 = Float.MAX_VALUE
            var s1 = -Float.MAX_VALUE
            var t0 = Float.MAX_VALUE
            var t1 = -Float.MAX_VALUE
            for (p in h) {
                val s = p[0] * ux + p[1] * uy
                val t = -p[0] * uy + p[1] * ux
                s0 = min(s0, s); s1 = max(s1, s); t0 = min(t0, t); t1 = max(t1, t)
            }
            if ((s1 - s0) * (t1 - t0) < area) {
                area = (s1 - s0) * (t1 - t0)
                val s = (s0 + s1) / 2
                val t = (t0 + t1) / 2
                var ang = atan2(uy, ux)
                var bw = s1 - s0
                var bh = t1 - t0
                // 统一成 -45°..45°：接近水平的行角度小；竖着的行 h > w，由方向判断处理
                val q = Math.PI.toFloat() / 2
                while (ang > q / 2) { ang -= q; val z = bw; bw = bh; bh = z }
                while (ang < -q / 2) { ang += q; val z = bw; bw = bh; bh = z }
                best = Box(s * ux - t * uy, s * uy + t * ux, bw, bh, ang)
            }
        }
        return best
    }

    // ------------------------------------------------------------------
    // 认字
    // ------------------------------------------------------------------

    /** 把一行字摆正并缩放到高 48；turn 为额外旋转（弧度），用于试探横着、倒着的情况 */
    private fun crop(img: PageFlattener.Image, b: Box, turn: Float): PageFlattener.Image {
        val quarter = abs(sin(turn)) > 0.5f
        val bw = if (quarter) b.h else b.w
        val bh = if (quarter) b.w else b.h
        val a = b.angle + turn
        val h = 48
        val w = ceil(bw / bh * h).toInt().coerceIn(16, 2400)
        val step = bh / h
        val ca = cos(a)
        val sa = sin(a)
        val n = step.roundToInt().coerceIn(1, 4) // 缩小时多点平均，避免笔画断裂
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0
            var g = 0
            var bl = 0
            for (j in 0 until n) for (i in 0 until n) {
                val u = ((x + (i + 0.5f) / n) / w - 0.5f) * bw
                val v = ((y + (j + 0.5f) / n) / h - 0.5f) * bh
                val c = PageFlattener.bilinear(img, b.cx + u * ca - v * sa - 0.5f, b.cy + u * sa + v * ca - 0.5f)
                r += PixelOps.red(c)
                g += PixelOps.green(c)
                bl += PixelOps.blue(c)
            }
            val m = n * n
            out[y * w + x] = PixelOps.argb(r / m, g / m, bl / m)
        }
        return PageFlattener.Image(out, w, h)
    }

    private fun read(line: PageFlattener.Image): Pair<String, Float> {
        val w = line.w
        val n = w * line.h
        val pad = max(w, 160)
        val x = FloatArray(3 * pad * line.h)
        for (y in 0 until line.h) for (i in 0 until w) {
            val c = line.px[y * w + i]
            val k = y * pad + i
            x[k] = PixelOps.blue(c) / 127.5f - 1f
            x[pad * line.h + k] = PixelOps.green(c) / 127.5f - 1f
            x[2 * pad * line.h + k] = PixelOps.red(c) / 127.5f - 1f
        }
        check(n > 0)
        val s = rec ?: open("ocr_rec.onnx", 1).also { rec = it }
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(x), longArrayOf(1, 3, 48, pad.toLong())).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val idx = (r["best_index"].get() as OnnxTensor).longBuffer
                val sc = (r["best_score"].get() as OnnxTensor).floatBuffer
                val sb = StringBuilder()
                var sum = 0f
                var cnt = 0
                var prev = 0L
                while (idx.hasRemaining()) {
                    val i = idx.get()
                    val p = sc.get()
                    if (i != 0L && i != prev) {
                        // 0 是空白符，最后一个是空格
                        sb.append(dict.getOrNull(i.toInt() - 1) ?: " ")
                        sum += p
                        cnt++
                    }
                    prev = i
                }
                return sb.toString() to if (cnt == 0) 0f else sum / cnt
            }
        }
    }

    // ------------------------------------------------------------------
    // 整页方向
    // ------------------------------------------------------------------

    /** 取几条较长的行，各个方向都读一遍，哪个方向认得最清楚就是正的 */
    private fun pageTurn(img: PageFlattener.Image, boxes: List<Box>): Int {
        val long = boxes.filter { max(it.w, it.h) > min(it.w, it.h) * 3 }.sortedByDescending { max(it.w, it.h) }
        if (long.size < 3) return 0
        val vertical = long.count { it.h > it.w } > long.size * 0.6
        // 中间长度的行最有代表性，避开整行横线和页眉
        val pick = long.filter { (it.h > it.w) == vertical }.let { l -> l.drop(l.size / 6).take(5) }
        fun conf(turn: Float) = pick.map { val (t, s) = read(crop(img, it, turn)); if (t.length < 2) 0f else s }.average()
        val q = Math.PI.toFloat() / 2
        return if (vertical) {
            // 文字从上往下走：照片需要逆时针转 90°（即顺时针 270°）
            if (conf(q) >= conf(-q)) 270 else 90
        } else {
            val up = conf(0f)
            if (up > 0.85 || conf(2 * q) < up + 0.12) 0 else 180
        }
    }

    companion object {
        @Volatile
        var yieldWhile: () -> Boolean = { false }

        @Volatile
        var instance: OcrEngine? = null

        fun fromAssets(context: Context): OcrEngine {
            val app = context.applicationContext
            return OcrEngine { name -> app.assets.open(name).use { it.readBytes() } }
        }

        /**
         * 归并段落，返回每一行所属段落的序号；lines 需已按阅读顺序排列。
         * 新段落的标志：首行缩进、上一行没写到右边、行距突然变大、字号变化；同一高度并排的多块（表格）各自成段。
         */
        fun paragraphIds(lines: List<Line>): List<Int> {
            if (lines.isEmpty()) return emptyList()
            val hs = lines.map { it.box.h }.sorted()
            val hm = hs[hs.size / 2]
            val body = lines.filter { abs(it.box.h - hm) < hm * 0.3f }
            val lefts = body.map { it.box.left }.sorted()
            val rights = body.map { it.box.right }.sorted()
            val bodyLeft = lefts[lefts.size / 10]
            val bodyRight = rights[rights.size * 9 / 10]
            val gaps = lines.zipWithNext { a, b -> b.box.cy - a.box.cy }.filter { it > hm * 0.7f }.sorted()
            val gap = if (gaps.isEmpty()) hm * 2 else gaps[gaps.size / 2]
            var id = 0
            return lines.mapIndexed { i, l ->
                if (i > 0) {
                    val p = lines[i - 1]
                    // 同一行被印章、空格断成几截的接起来；隔得远的是表格或分栏
                    fun row(a: Line, b: Line) = abs(b.box.cy - a.box.cy) < hm * 0.5f
                    fun far(a: Line, b: Line) = row(a, b) && b.box.left - a.box.right > hm * 0.9f
                    if (row(p, l)) {
                        if (far(p, l)) id++
                        return@mapIndexed id
                    }
                    val new = lines.getOrNull(i + 1)?.let { far(l, it) } == true ||
                        l.box.left > bodyLeft + hm * 1.1f ||
                        p.box.right < bodyRight - hm * 2.2f ||
                        l.box.cy - p.box.cy > gap * 1.45f ||
                        abs(l.box.h - p.box.h) > min(l.box.h, p.box.h) * 0.3f
                    if (new) id++
                }
                id
            }
        }

        /** 阅读顺序：先分行，再从左到右 */
        fun sortReading(lines: List<Line>): List<Line> {
            val rows = ArrayList<ArrayList<Line>>()
            for (l in lines.sortedBy { it.box.cy }) {
                val row = rows.lastOrNull()
                if (row != null && l.box.cy - row.map { it.box.cy }.average() < min(l.box.h, row[0].box.h) * 0.5) row += l else rows += arrayListOf(l)
            }
            return rows.flatMap { r -> r.sortedBy { it.box.left } }
        }
    }
}
