package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import org.opencv.android.OpenCVLoader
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

    /** 同上，但装订好的合同 / 书摊开时，左右两页分别返回（先左后右） */
    fun detectPages(bitmap: Bitmap): List<PageFlattener.Shape> =
        analyse(bitmap) { px, w, h -> PageDetector.detectPages(px, w, h) }.orEmpty()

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

    /** 只在缩略图上比较各种拉法，选出最平的一种；null 表示不用动 */
    private fun pickPlan(photo: PageFlattener.Image, shape: PageFlattener.Shape?, maxSide: Int, straighten: Boolean): PageFlattener.Plan? {
        val small = PageFlattener.shrink(photo, max(1, max(photo.w, photo.h) / 1100))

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
        }

        val geo = Try(if (shape == null) PageFlattener.identity(photo) else PageFlattener.flattenPlan(photo, shape, maxSide))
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
