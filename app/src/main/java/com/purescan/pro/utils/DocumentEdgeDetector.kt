package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import org.opencv.android.OpenCVLoader
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 归一化坐标点（0..1） */
data class NPoint(val x: Float, val y: Float)

/** 归一化四边形：左上、右上、右下、左下 */
data class Quad(val tl: NPoint, val tr: NPoint, val br: NPoint, val bl: NPoint) {
    val points: List<NPoint> get() = listOf(tl, tr, br, bl)

    fun with(index: Int, p: NPoint): Quad = when (index) {
        0 -> copy(tl = p)
        1 -> copy(tr = p)
        2 -> copy(br = p)
        else -> copy(bl = p)
    }

    fun isFull(eps: Float = 0.005f): Boolean =
        tl.x < eps && tl.y < eps && tr.x > 1 - eps && tr.y < eps &&
            br.x > 1 - eps && br.y > 1 - eps && bl.x < eps && bl.y > 1 - eps

    /** 防止用户把角点拖得交叉：重新排序 */
    fun normalized(): Quad = sortCorners(points.map { it.x to it.y })

    fun encode(): String = points.joinToString(",") { "${it.x},${it.y}" }

    companion object {
        val FULL = Quad(NPoint(0f, 0f), NPoint(1f, 0f), NPoint(1f, 1f), NPoint(0f, 1f))

        fun decode(s: String?): Quad? {
            if (s.isNullOrBlank()) return null
            val v = s.split(",").mapNotNull { it.toFloatOrNull() }
            if (v.size != 8) return null
            return Quad(NPoint(v[0], v[1]), NPoint(v[2], v[3]), NPoint(v[4], v[5]), NPoint(v[6], v[7]))
        }

        fun rect(l: Float, t: Float, r: Float, b: Float) =
            Quad(NPoint(l, t), NPoint(r, t), NPoint(r, b), NPoint(l, b))

        fun sortCorners(pts: List<Pair<Float, Float>>): Quad {
            val tl = pts.minByOrNull { it.first + it.second }!!
            val br = pts.maxByOrNull { it.first + it.second }!!
            val tr = pts.minByOrNull { it.second - it.first }!!
            val bl = pts.maxByOrNull { it.second - it.first }!!
            return Quad(
                NPoint(tl.first, tl.second), NPoint(tr.first, tr.second),
                NPoint(br.first, br.second), NPoint(bl.first, bl.second)
            )
        }
    }
}

/** 位图层面的入口：检测见 [PageDetector]，拉平见 [PageFlattener]。 */
object DocumentEdgeDetector {

    @Volatile
    private var ready: Boolean? = null

    @Suppress("DEPRECATION")
    fun init(): Boolean {
        ready?.let { return it }
        val ok = try {
            OpenCVLoader.initDebug()
        } catch (t: Throwable) {
            Log.e("EdgeDetector", "OpenCV 加载失败", t)
            false
        }
        ready = ok
        return ok
    }

    /** 仅供电脑上的单元测试使用：动态库已由测试环境加载 */
    internal fun markLoaded() { ready = true }

    /** 实时预览用：只检测四角，检测失败返回 null */
    fun detect(bitmap: Bitmap): Quad? = detectShape(bitmap, curves = false)?.quad

    /** 拍照后处理用：四角 + 弯曲的边 + 需要收掉的下层页边 */
    fun detectShape(bitmap: Bitmap, curves: Boolean = true): PageFlattener.Shape? =
        analyse(bitmap) { px, w, h -> PageDetector.detect(px, w, h, curves) }

    /**
     * 同上，但装订好的合同 / 书摊开时，左右两页分别返回（先左后右）。
     * 先看纸边和书缝；没找到纸，或者找到的“一页”太宽、伸出了画面，再靠文字的排布判断一次。
     */
    fun detectPages(bitmap: Bitmap): List<PageFlattener.Shape> {
        var sure = false
        var broken = false
        val byEdge = analyse(bitmap) { px, w, h ->
            PageDetector.detectPages(px, w, h).also {
                broken = it.size == 1 && TableLines.cutsTable(PixelOps.luminance(px), w, h, it[0].quad)
                sure = it.size == 1 && !broken && plainPage(px, w, h, it[0].quad)
            }
        }.orEmpty()
        // 影子把表格隔成两半，只认出了半张：改为靠文字找整张纸
        if (broken) findByText(bitmap, false)?.let { t -> trace?.invoke("纸边切在表格中间"); return t.pages.map { PageFlattener.Shape(it) } }
        if (sure) return byEdge
        if (byEdge.size > 1) {
            // 靠外那侧伸出画面、又明显窄一截：多半是没拍全的旁页，看看字是不是断的
            if (!halfPage(byEdge[0].quad, byEdge[1].quad, bitmap.width, bitmap.height)) return byEdge
            val t = findByText(bitmap, true) ?: return byEdge
            if (t.pages.size > 1) return byEdge
            // 留下与完整那页重合的一个，纸边仍用按轮廓找到的（弯边更准）
            fun mid(q: Quad) = q.points.map { it.x }.average() to q.points.map { it.y }.average()
            val (x, y) = mid(t.pages[0])
            return listOf(byEdge.minByOrNull { val (a, b) = mid(it.quad); hypot(a - x, b - y) }!!)
        }
        val byText = findByText(bitmap, byEdge.isNotEmpty()) ?: return byEdge
        return byText.pages.map { PageFlattener.Shape(it) }
    }

    /**
     * 按要求把 whole 这一块分成两半（照片里先左后右；turned 时先上后下）。
     * 有书缝就沿书缝，看不出来就从中间。
     */
    fun cutInTwo(photo: Bitmap, whole: Quad, turned: Boolean): Pair<Quad, Quad> {
        val hm = PageFlattener.Homography.fromUnitSquare(whole, 1f, 1f)
        fun at(u: Double, v: Double) = NPoint(hm.x(u, v).toFloat(), hm.y(u, v).toFloat())
        var from = 0.5
        var to = 0.5
        val found = findByText(photo, true)?.pages ?: detectPages(photo).map { it.quad }
        if (found.isNotEmpty()) {
            // 分出来的页里，靠近中间的那条边就是书缝
            val inv = hm.inverse()
            fun pos(p: NPoint) = if (turned) inv.y(p.x.toDouble(), p.y.toDouble()) else inv.x(p.x.toDouble(), p.y.toDouble())
            val sides = found.flatMap { q -> if (turned) listOf(q.tl to q.tr, q.bl to q.br) else listOf(q.tl to q.bl, q.tr to q.br) }
                .map { pos(it.first) to pos(it.second) }
                .filter { (a, b) -> a in 0.2..0.8 && b in 0.2..0.8 && abs(a - b) < 0.2 }
            sides.minByOrNull { (a, b) -> abs((a + b) / 2 - 0.5) }?.let { from = it.first; to = it.second }
        }
        return if (turned) {
            val l = at(0.0, from)
            val r = at(1.0, to)
            Quad(whole.tl, whole.tr, r, l) to Quad(l, r, whole.br, whole.bl)
        } else {
            val t = at(from, 0.0)
            val b = at(to, 1.0)
            Quad(whole.tl, t, b, whole.bl) to Quad(t, whole.tr, whole.br, b)
        }
    }

    /** 相邻两页拼回去的外框 */
    fun union(a: Quad, b: Quad): Quad {
        fun mid(q: Quad) = q.points.map { it.x }.average() to q.points.map { it.y }.average()
        val (ax, ay) = mid(a)
        val (bx, by) = mid(b)
        return if (abs(ax - bx) >= abs(ay - by)) {
            val (l, r) = if (ax <= bx) a to b else b to a
            Quad(l.tl, r.tr, r.br, l.bl)
        } else {
            val (t, d) = if (ay <= by) a to b else b to a
            Quad(t.tl, t.tr, d.br, d.bl)
        }
    }

    private fun halfPage(a: Quad, b: Quad, w: Int, h: Int): Boolean {
        fun d(p: NPoint, q: NPoint) = hypot((p.x - q.x) * w, (p.y - q.y) * h)
        fun area(q: Quad) = (d(q.tl, q.tr) + d(q.bl, q.br)) * (d(q.tl, q.bl) + d(q.tr, q.br))
        val small = if (area(a) < area(b)) a else b
        fun out(v: Float) = v < 0.012f || v > 0.988f
        return area(small) < 0.85f * max(area(a), area(b)) &&
            small.points.let { p -> p.count { out(it.x) } >= 2 || p.count { out(it.y) } >= 2 }
    }

    /**
     * 一眼就能确定是普通单页：四边都在画面里，不偏方，而且字是顺着短边写的。
     * 两页摊开时外形也接近 A 系列比例，只有字行方向不同（顺着长边），所以必须看字。只看缩略图，几毫秒。
     */
    private fun plainPage(px: IntArray, w: Int, h: Int, q: Quad): Boolean {
        val a = PageFlattener.estimateAspect(q, w, h)
        if (max(a, 1 / a) < 1.25f) return false
        if (q.points.count { it.x < 0.012f || it.x > 0.988f || it.y < 0.012f || it.y > 0.988f } >= 2) return false
        val hm = PageFlattener.Homography.fromUnitSquare(q, w.toFloat(), h.toFloat())
        // 行 = 长边方向 400 格，列 = 短边方向 288 格
        val n = 400
        val m = 288
        val g = IntArray(n * m)
        for (i in 0 until n) for (j in 0 until m) {
            val l = 0.05 + 0.9 * i / (n - 1)
            val t = 0.05 + 0.9 * j / (m - 1)
            val u = if (a > 1) l else t
            val v = if (a > 1) t else l
            val x = hm.x(u, v).roundToInt().coerceIn(0, w - 1)
            val y = hm.y(u, v).roundToInt().coerceIn(0, h - 1)
            g[i * m + j] = PixelOps.lumOf(px[y * w + x])
        }
        /** 切成 48 格宽的窄条，看每条沿 along 方向一行深一行浅的程度，取中间值 */
        fun stripes(len: Int, wide: Int, at: (Int, Int) -> Int): Float {
            val e = FloatArray(wide / 48) { k ->
                val p = FloatArray(len) { i -> var s = 0; for (c in k * 48 until (k + 1) * 48) s += at(i, c); s / 48f }
                var d = 0f
                for (i in 3 until len) d += abs(p[i] - p[i - 3])
                d / (len - 3)
            }
            e.sort()
            return e[e.size / 2]
        }
        val acrossShort = stripes(n, m) { i, c -> g[i * m + c] }
        val acrossLong = stripes(m, n) { i, c -> g[c * m + i] }
        trace?.invoke("字行方向 ${acrossShort / max(0.01f, acrossLong)}")
        return acrossShort > acrossLong * 1.08f
    }

    private fun findByText(bitmap: Bitmap, splitOnly: Boolean): TextLayout.Found? {
        val ocr = OcrEngine.instance ?: return null
        return try {
            val k = min(1f, 1280f / max(bitmap.width, bitmap.height))
            val small = if (k < 1f) shrink(bitmap, (bitmap.width * k).roundToInt(), (bitmap.height * k).roundToInt()) else bitmap
            val img = PageFlattener.Image(PixelOps.pixelsOf(small), small.width, small.height)
            if (small !== bitmap) small.recycle()
            TextLayout.find(img, ocr.findLines(img, 960f), splitOnly)
        } catch (t: Throwable) {
            Log.w("EdgeDetector", "按文字分页失败", t)
            null
        }
    }

    private fun <T> analyse(bitmap: Bitmap, block: (IntArray, Int, Int) -> T?): T? {
        if (!init()) return null
        return try {
            val scale = min(1f, PageDetector.WORK_SIDE.toFloat() / max(bitmap.width, bitmap.height))
            val w = max(16, (bitmap.width * scale).roundToInt())
            val h = max(16, (bitmap.height * scale).roundToInt())
            val small = if (scale < 1f) shrink(bitmap, w, h) else bitmap
            val px = PixelOps.pixelsOf(small)
            if (small !== bitmap) small.recycle()
            block(px, w, h)
        } catch (t: Throwable) {
            Log.w("EdgeDetector", "检测失败", t)
            null
        }
    }

    /** 测试时用来看判断依据 */
    internal var trace: ((String) -> Unit)? = null

    /** 曲面还原模型；为 null 时只用几何法 */
    @Volatile
    var model: UvDocModel? = null

    /**
     * 完全平的页面用几何法就够了，又快又不会被改坏；纸边弯曲或文字行起伏的，交给曲面还原模型。
     * 模型结果明显更差时退回几何法。
     */
    internal fun pickFlattest(photo: PageFlattener.Image, shape: PageFlattener.Shape?, maxSide: Int, straighten: Boolean = true): PageFlattener.Image {
        val plan = pickPlan(photo, shape, maxSide, straighten) ?: return photo
        return PageFlattener.render(photo, plan)
    }

    /** 只在缩略图上比较各种拉法，选出最平的一种，再扶正歪字；null 表示不用动 */
    private fun pickPlan(photo: PageFlattener.Image, shape: PageFlattener.Shape?, maxSide: Int, straighten: Boolean): PageFlattener.Plan? {
        val small = PageFlattener.shrink(photo, max(1, max(photo.w, photo.h) / 1100))
        val plan = flattest(photo, small, shape, maxSide, straighten)
        if (!straighten) return plan
        // 行平了，再看字是不是歪的；最后收掉多带进来的旁页和桌面
        val base = plan ?: PageFlattener.identity(photo)
        val look = PageFlattener.preview(small, photo, base)
        val lines = PageFlattener.textLines(look)
        val shear = PageShear.estimate(look, lines)
        trace?.invoke("字的歪斜 ${shear?.let { f -> (0..4).joinToString { "%.3f".format(f.at(0.2f, it / 4f)) } } ?: "正"}")
        val upright = if (shear != null) PageShear.plan(base, shear) else plan
        if (shape == null) return upright
        val cut = SideTrim.find(if (shear != null) PageFlattener.preview(small, photo, upright!!) else look, lines, shear) ?: return upright
        trace?.invoke("收边 $cut")
        return SideTrim.plan(upright ?: base, cut)
    }

    private fun flattest(photo: PageFlattener.Image, small: PageFlattener.Image, shape: PageFlattener.Shape?, maxSide: Int, straighten: Boolean): PageFlattener.Plan? {

        /** 方案 + 叠加文字行拉直之后的起伏 */
        class Try(base: PageFlattener.Plan) {
            private val look = PageFlattener.preview(small, photo, base)
            private val lines = PageFlattener.textLines(look)
            val before = PageFlattener.roughness(lines)
            private val warp = if (straighten) PageFlattener.estimateTextWarp(lines, look.h) else null
            val changed = warp != null
            val plan = if (warp == null) base else PageFlattener.straightenPlan(base, warp)
            val after: Float? by lazy {
                if (warp == null) before else PageFlattener.roughness(PageFlattener.preview(small, photo, plan))
            }
            init { trace?.invoke("拉平 文字行${lines.size} 起伏$before 拉直=$changed 之后$after") }
        }

        var geo = Try(if (shape == null) PageFlattener.identity(photo) else PageFlattener.flattenPlan(photo, shape, maxSide))
        // 弯边认错时（纸上的折痕、阴影被当成纸边）越拉越弯：再试一次只按四角拉，哪个平用哪个
        if (shape != null && shape.curved && (geo.before ?: 0f) > FLAT_ENOUGH * 3 && (geo.after ?: 0f) > FLAT_ENOUGH * 3) {
            val plain = Try(PageFlattener.flattenPlan(photo, PageFlattener.Shape(shape.quad, inset = shape.inset), maxSide))
            if ((plain.after ?: 1f) < geo.after!! * 0.7f) geo = plain
        }
        val asIs = geo.plan.takeIf { shape != null || geo.changed }
        val m = model ?: return asIs
        val bend = shape?.bend ?: 0f
        // 纸边是直的，文字行本来就平、或者简单拉直后就平了：不必动用模型
        if (bend < 0.008f) {
            val rough = geo.before
            if (rough == null || rough < FLAT_ENOUGH || (geo.after ?: 1f) < FLAT_ENOUGH) return asIs
        }
        val ai = PageFlattener.modelPlan(photo, small, shape ?: PageFlattener.Shape(Quad.FULL), maxSide, m)?.let { Try(it) } ?: return asIs
        val rg = geo.after
        val ra = ai.after
        return when {
            rg == null || ra == null -> if (bend >= 0.02f) ai.plan else asIs
            // 没有检测到纸边时模型缺少依据，必须明显更平才采用
            shape == null -> if (ra < rg * 0.8f) ai.plan else asIs
            ra <= rg * 2f + 0.0007f -> ai.plan
            else -> asIs
        }
    }

    /** 文字行起伏小于页高的 0.1%（A4 约 0.3 毫米）就算平 */
    private const val FLAT_ENOUGH = 0.001f

    /** 逐级减半再缩放，避免一次缩太多产生锯齿和摩尔纹 */
    private fun shrink(src: Bitmap, w: Int, h: Int): Bitmap {
        var cur = src
        while (cur.width / 2 >= w && cur.height / 2 >= h && cur.width / 2 > 0) {
            val n = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
            if (cur !== src) cur.recycle()
            cur = n
        }
        val out = Bitmap.createScaledBitmap(cur, w, h, true)
        if (cur !== src && cur !== out) cur.recycle()
        return out
    }

    /**
     * 拍照后的完整拉平：纸边拉直 -> 文字行拉直。返回新位图；什么都不需要做时返回 src 本身。
     * @param shape 为 null 时只做文字行拉直（例如 ML Kit 已裁好的页面）
     */
    fun flatten(src: Bitmap, shape: PageFlattener.Shape?, straighten: Boolean): Bitmap {
        val full = shape == null || (shape.quad.isFull() && !shape.curved)
        if (full && !straighten) return src
        val photo = PageFlattener.Image(PixelOps.pixelsOf(src), src.width, src.height)
        val r = pickFlattest(photo, if (full) null else shape, BitmapUtils.MAX_SIDE, straighten)
        if (r === photo) return src
        return PixelOps.bitmapOf(r.px, r.w, r.h)
    }

    /**
     * 透视校正：用 Matrix.setPolyToPoly 做 4 点透视变换，直接在 Canvas 上重采样。
     * 返回新位图（不回收 src）。
     */
    fun warp(src: Bitmap, quad: Quad): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val q = quad.normalized()
        val tl = q.tl.x * w to q.tl.y * h
        val tr = q.tr.x * w to q.tr.y * h
        val br = q.br.x * w to q.br.y * h
        val bl = q.bl.x * w to q.bl.y * h
        fun d(a: Pair<Float, Float>, b: Pair<Float, Float>) = hypot(a.first - b.first, a.second - b.second)
        var outW = max(d(tl, tr), d(bl, br))
        var outH = max(d(tl, bl), d(tr, br))
        // 不超过处理上限
        val limit = BitmapUtils.MAX_SIDE.toFloat()
        val s = min(1f, limit / max(outW, outH))
        outW = max(16f, outW * s)
        outH = max(16f, outH * s)
        val srcPts = floatArrayOf(tl.first, tl.second, tr.first, tr.second, br.first, br.second, bl.first, bl.second)
        val dstPts = floatArrayOf(0f, 0f, outW, 0f, outW, outH, 0f, outH)
        val m = Matrix()
        m.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        val out = Bitmap.createBitmap(outW.roundToInt(), outH.roundToInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /** 读取文件 -> （可选）检测 -> 校正，返回裁剪后的位图 */
    fun cropFile(path: String, quad: Quad?, autoDetect: Boolean, maxSide: Int = BitmapUtils.MAX_SIDE): Bitmap? {
        val src = BitmapUtils.decodeSampled(path, maxSide) ?: return null
        val q = quad ?: if (autoDetect) detect(src) else null
        if (q == null || q.isFull()) return src
        val out = warp(src, q)
        src.recycle()
        return out
    }
}
