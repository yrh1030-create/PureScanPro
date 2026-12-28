package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 一键去手写（还原空白签证单 / 申请表）。
 *
 * 双保险技术方案：
 *  - [SegmentationModel]：预留 LiteRT / ONNX Runtime 手写分割模型接口，注册后“全笔迹清除”优先使用；
 *  - 内置零依赖算法引擎（开箱即用）：
 *      ① 去彩笔/蓝黑笔模式：背景均衡 + HSV 色相分离去除蓝/红/其他彩色墨迹 + 铅笔淡灰迹去除；
 *      ② 全笔迹智能清除模式：表格线保护（长游程检测）+ 连通域字形聚合 + 字高/笔画宽度特征判别手写；
 *      ③ [EditSession]：双图层（原图层 / 结果层）手动涂抹，橡皮擦补擦 + 还原笔恢复，支持撤销/重做。
 */
object HandwritingRemovalUtils {

    data class ColorOptions(
        val blue: Boolean = true,
        val red: Boolean = true,
        /** 默认不擦：照片里印刷字常常发灰，和铅笔分不开，擦了会把正文弄花 */
        val pencil: Boolean = false,
        val otherColors: Boolean = true,
    )

    /** restoreSource：仅做了背景均衡的“原图层”（供还原笔使用）；cleaned：自动去除后的结果层 */
    class Result(val restoreSource: Bitmap, val cleaned: Bitmap)

    /** 端侧手写分割模型接口（LiteRT / ONNX 预留） */
    interface SegmentationModel {
        val name: String
        fun isAvailable(): Boolean
        /** 返回长度为 width*height 的掩码，true 表示该像素属于手写笔迹；返回 null 则回落到内置算法 */
        fun predictHandwritingMask(src: Bitmap): BooleanArray?
    }

    @Volatile
    var model: SegmentationModel? = null

    private val WHITE = Color.WHITE

    fun hue(r: Int, g: Int, b: Int): Float {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = (mx - mn).toFloat()
        if (d == 0f) return 0f
        val h = when (mx) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return if (h < 0f) h + 360f else h
    }

    // ------------------------------------------------------------------
    // 模式一：去彩笔 / 蓝黑笔 / 红笔 / 铅笔
    // ------------------------------------------------------------------

    /**
     * @param paper 同一页去过阴影、白底黑字的成品（和 src 一样大）。给了就在 src 上找彩色笔迹、从 paper 上擦掉，
     * 印刷字和纸面都用干净的那份，不会发灰、不带纸纹。
     */
    fun removeColoredInk(src: Bitmap, opt: ColorOptions, paper: Bitmap? = null): Result {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 1f)
        val restore = PixelOps.bitmapOf(px, w, h)

        val lum = IntArray(n)
        val chroma = IntArray(n)
        val dark = BooleanArray(n)
        val veryDark = BooleanArray(n)
        for (i in 0 until n) {
            val c = px[i]
            val r = PixelOps.red(c)
            val g = PixelOps.green(c)
            val b = PixelOps.blue(c)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val l = (77 * r + 150 * g + 29 * b) shr 8
            lum[i] = l
            chroma[i] = mx - mn
            dark[i] = l < 150 && chroma[i] < 60
            veryDark[i] = l < 105 && chroma[i] < 50
        }
        // 表格线保护
        val lines = detectTableLines(dark, w, h, max(30, w / 20), max(30, h / 30))
        // 印刷体黑字附近的灰色抗锯齿边缘不当作铅笔迹
        val nearPrint = PixelOps.dilate(veryDark, w, h, 2)
        val removed = BooleanArray(n)

        for (i in 0 until n) {
            val c = px[i]
            val r = PixelOps.red(c)
            val g = PixelOps.green(c)
            val b = PixelOps.blue(c)
            val mx = max(r, max(g, b))
            val ch = chroma[i]
            val l = lum[i]
            val colored = (ch >= 40 && mx >= 60) || (mx > 0 && ch * 100 / mx >= 40 && ch >= 22)
            if (colored) {
                val hu = hue(r, g, b)
                val isBlue = hu >= 170f && hu < 290f
                val isRed = hu < 25f || hu >= 315f
                val remove = (isBlue && opt.blue) || (isRed && opt.red) || (!isBlue && !isRed && opt.otherColors)
                if (remove) {
                    if (lines[i]) {
                        // 笔迹与表格线交叉处：保留线条连续性
                        px[i] = PixelOps.gray(min(l, 70))
                    } else {
                        px[i] = WHITE
                        removed[i] = true
                    }
                }
            } else if (opt.pencil && !lines[i] && !nearPrint[i] && ch < 30 && l in 95..214) {
                px[i] = WHITE
                removed[i] = true
            } else if (!lines[i] && l >= 215 && ch < 40) {
                px[i] = WHITE // 背景净化
            }
        }
        // 清除被删笔迹周围残留的浅色光晕
        val halo = PixelOps.dilate(removed, w, h, 1)
        for (i in 0 until n) {
            if (halo[i] && !removed[i] && !lines[i] && !veryDark[i] && lum[i] > 120) px[i] = WHITE
        }
        if (paper == null || paper.width != w || paper.height != h) return Result(restore, PixelOps.bitmapOf(px, w, h))
        restore.recycle()
        val clean = PixelOps.pixelsOf(paper)
        val base = PixelOps.bitmapOf(clean, w, h)
        val rim = PixelOps.dilate(removed, w, h, 3)
        for (i in 0 until n) {
            val c = clean[i]
            val ch = max(PixelOps.red(c), max(PixelOps.green(c), PixelOps.blue(c))) - min(PixelOps.red(c), min(PixelOps.green(c), PixelOps.blue(c)))
            // 成品里笔迹会加深变粗一点：紧挨着的彩色边也擦掉，黑字不动
            if (removed[i] || (halo[i] && !veryDark[i] && !lines[i]) || (rim[i] && ch >= 22 && !lines[i])) clean[i] = WHITE
            else if (lines[i] && ch >= 22) clean[i] = PixelOps.gray(min(lum[i], 70))
        }
        return Result(base, PixelOps.bitmapOf(clean, w, h))
    }

    // ------------------------------------------------------------------
    // 模式二：全笔迹智能清除（含纯黑中性笔）
    // ------------------------------------------------------------------

    /**
     * @param sensitivity 0..1，越大清除越激进
     */
    fun removeAllHandwriting(src: Bitmap, sensitivity: Float, opt: ColorOptions = ColorOptions(), paper: Bitmap? = null): Result {
        model?.let { m ->
            if (m.isAvailable()) {
                val mask = runCatching { m.predictHandwritingMask(src) }.getOrNull()
                if (mask != null && mask.size == src.width * src.height) return applyModelMask(src, mask)
            }
        }
        // 先去掉彩色 / 铅笔迹
        val color = removeColoredInk(src, opt, paper)
        val cleaned = color.cleaned
        val w = cleaned.width
        val h = cleaned.height

        // 在 ≤1600px 的分析图上做版面分析
        val aScale = min(1f, 1600f / max(w, h))
        val aw = max(8, (w * aScale).roundToInt())
        val ah = max(8, (h * aScale).roundToInt())
        val small = if (aScale < 1f) Bitmap.createScaledBitmap(cleaned, aw, ah, true) else cleaned
        val sl = PixelOps.luminance(PixelOps.pixelsOf(small))
        if (small !== cleaned) small.recycle()
        val an = aw * ah
        val ink = BooleanArray(an) { sl[it] < 150 }
        val lines = detectTableLines(ink, aw, ah, max(20, aw / 20), max(20, ah / 30))
        val text = BooleanArray(an) { ink[it] && !lines[it] }

        // 1) 原始连通域 -> 估计常见字符高度
        val labels = IntArray(an)
        val raw = labelComponents(text, aw, ah, labels)
        val hEst = modeValue(raw.map { it.height }, 4, max(5, ah / 8)) ?: 16

        // 2) 膨胀聚合成“字形块”
        val r = max(1, (hEst * 0.22f).roundToInt())
        val blobMask = PixelOps.dilate(text, aw, ah, r)
        val blobLabels = labels // 复用内存
        blobLabels.fill(0)
        val blobs = labelComponents(blobMask, aw, ah, blobLabels)
        val nb = blobs.size

        // 3) 笔画宽度
        val sw = strokeWidths(text, aw, ah)
        val inkCount = IntArray(nb)
        val strokeHist = Array(nb) { IntArray(33) }
        for (i in 0 until an) {
            if (!text[i]) continue
            val b = blobLabels[i] - 1
            if (b < 0) continue
            inkCount[b]++
            strokeHist[b][min(sw[i], 32)]++
        }
        val strokeMed = IntArray(nb) { b ->
            val hist = strokeHist[b]
            val half = inkCount[b] / 2
            var cum = 0
            var med = 1
            for (k in 0..32) {
                cum += hist[k]
                if (cum > half) { med = k; break }
            }
            med
        }
        val heights = IntArray(nb) { max(1, blobs[it].height - 2 * r) }
        val widths = IntArray(nb) { max(1, blobs[it].width - 2 * r) }

        // 印刷体字高 / 笔画宽度众数
        val hpCandidates = (0 until nb).filter { inkCount[it] > 0 && heights[it] >= hEst / 2 && heights[it] <= hEst * 3 }
            .map { heights[it] }
        val hp = (modeValue(hpCandidates, 2, max(3, hEst * 3)) ?: hEst).coerceAtLeast(4)
        val spCandidates = (0 until nb).filter {
            inkCount[it] > 0 && heights[it] >= hp * 0.75f && heights[it] <= hp * 1.3f
        }.map { strokeMed[it] }
        val sp = (modeValue(spCandidates, 1, 32) ?: 2).coerceAtLeast(1)

        val threshold = when {
            sensitivity >= 0.67f -> 2
            sensitivity >= 0.34f -> 3
            else -> 4
        }
        val isHand = BooleanArray(nb)
        for (b in 0 until nb) {
            if (inkCount[b] == 0) continue
            val bh = heights[b]
            val bw = widths[b]
            if (bh > hp * 6 && bw > hp * 6) continue // 大块图形 / Logo / 图片：保留
            if (bh < hp * 0.35f && bw < hp * 0.35f) continue // 标点、小点：保留
            var score = 0
            val hr = bh.toFloat() / hp
            if (hr > 1.6f) score += 2 else if (hr > 1.3f) score += 1
            val sr = strokeMed[b].toFloat() / sp
            if (sr > 1.5f || sr < 0.6f) score += 2 else if (sr > 1.25f || sr < 0.78f) score += 1
            val fill = inkCount[b].toFloat() / (bw.toFloat() * bh)
            if (bh > hp * 1.2f && fill < 0.12f) score += 1
            isHand[b] = score >= threshold
        }
        val handSmall = BooleanArray(an) { i ->
            text[i] && blobLabels[i] > 0 && isHand[blobLabels[i] - 1]
        }
        val handDil = PixelOps.dilate(handSmall, aw, ah, 1)

        // 4) 映射回全分辨率并擦除
        val px = PixelOps.pixelsOf(cleaned)
        val fx = aw.toFloat() / w
        val fy = ah.toFloat() / h
        for (y in 0 until h) {
            val sy = min(ah - 1, (y * fy).toInt())
            val row = y * w
            for (x in 0 until w) {
                val sx = min(aw - 1, (x * fx).toInt())
                if (handDil[sy * aw + sx]) {
                    val i = row + x
                    if (PixelOps.lumOf(px[i]) < 245) px[i] = WHITE
                }
            }
        }
        cleaned.recycle()
        return Result(color.restoreSource, PixelOps.bitmapOf(px, w, h))
    }

    private fun applyModelMask(src: Bitmap, mask: BooleanArray): Result {
        val w = src.width
        val h = src.height
        val px = PixelOps.pixelsOf(src)
        PixelOps.normalize(src, px, 1f)
        val restore = PixelOps.bitmapOf(px, w, h)
        val m = PixelOps.dilate(mask, w, h, 1)
        for (i in px.indices) if (m[i]) px[i] = WHITE
        return Result(restore, PixelOps.bitmapOf(px, w, h))
    }

    // ------------------------------------------------------------------
    // 表格线保护：长游程检测（容忍 ±1 行的轻微倾斜和 ≤3px 的断点）
    // ------------------------------------------------------------------

    fun detectTableLines(dark: BooleanArray, w: Int, h: Int, minLenH: Int, minLenV: Int): BooleanArray {
        val out = BooleanArray(w * h)
        fun bandH(x: Int, y: Int): Boolean =
            dark[y * w + x] || (y > 0 && dark[(y - 1) * w + x]) || (y < h - 1 && dark[(y + 1) * w + x])

        fun bandV(x: Int, y: Int): Boolean =
            dark[y * w + x] || (x > 0 && dark[y * w + x - 1]) || (x < w - 1 && dark[y * w + x + 1])

        for (y in 0 until h) {
            val row = y * w
            var x = 0
            while (x < w) {
                if (!bandH(x, y)) { x++; continue }
                var end = x
                var k = x
                var gap = 0
                while (k < w) {
                    if (bandH(k, y)) { end = k; gap = 0 } else { gap++; if (gap > 3) break }
                    k++
                }
                if (end - x + 1 >= minLenH) {
                    for (t in x..end) if (dark[row + t]) out[row + t] = true
                }
                x = end + 1
            }
        }
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                if (!bandV(x, y)) { y++; continue }
                var end = y
                var k = y
                var gap = 0
                while (k < h) {
                    if (bandV(x, k)) { end = k; gap = 0 } else { gap++; if (gap > 3) break }
                    k++
                }
                if (end - y + 1 >= minLenV) {
                    for (t in y..end) if (dark[t * w + x]) out[t * w + x] = true
                }
                y = end + 1
            }
        }
        return PixelOps.dilate(out, w, h, 1)
    }

    // ------------------------------------------------------------------
    // 连通域 / 笔画宽度
    // ------------------------------------------------------------------

    class Comp(var minX: Int, var minY: Int, var maxX: Int, var maxY: Int, var count: Int) {
        val width get() = maxX - minX + 1
        val height get() = maxY - minY + 1
    }

    /** 8 邻域连通域标记，labels 从 1 开始 */
    fun labelComponents(mask: BooleanArray, w: Int, h: Int, labels: IntArray): List<Comp> {
        val comps = ArrayList<Comp>()
        val stack = IntArray(w * h)
        var next = 1
        for (start in 0 until w * h) {
            if (!mask[start] || labels[start] != 0) continue
            val comp = Comp(start % w, start / w, start % w, start / w, 0)
            var sp = 0
            stack[sp++] = start
            labels[start] = next
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                comp.count++
                if (x < comp.minX) comp.minX = x
                if (x > comp.maxX) comp.maxX = x
                if (y < comp.minY) comp.minY = y
                if (y > comp.maxY) comp.maxY = y
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val q = ny * w + nx
                        if (mask[q] && labels[q] == 0) {
                            labels[q] = next
                            stack[sp++] = q
                        }
                    }
                }
            }
            comps += comp
            next++
        }
        return comps
    }

    /** 每个墨迹像素的笔画宽度 ≈ min(水平游程, 垂直游程) */
    fun strokeWidths(mask: BooleanArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var x = 0
            while (x < w) {
                if (!mask[row + x]) { x++; continue }
                var e = x
                while (e < w && mask[row + e]) e++
                val len = e - x
                for (k in x until e) out[row + k] = len
                x = e
            }
        }
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                if (!mask[y * w + x]) { y++; continue }
                var e = y
                while (e < h && mask[e * w + x]) e++
                val len = e - y
                for (k in y until e) {
                    val i = k * w + x
                    if (len < out[i]) out[i] = len
                }
                y = e
            }
        }
        return out
    }

    /** 在 [lo, hi] 内统计众数（2 像素分箱） */
    private fun modeValue(values: List<Int>, lo: Int, hi: Int): Int? {
        if (hi < lo) return null
        val bins = IntArray((hi - lo) / 2 + 2)
        var any = false
        for (v in values) {
            if (v < lo || v > hi) continue
            bins[(v - lo) / 2]++
            any = true
        }
        if (!any) return null
        var best = 0
        for (i in bins.indices) if (bins[i] > bins[best]) best = i
        return lo + best * 2 + 1
    }

    // ------------------------------------------------------------------
    // 双图层手动精修：橡皮擦（补擦残留笔迹）/ 还原笔（恢复误删的表格线或印刷字）
    // ------------------------------------------------------------------

    enum class BrushTool { ERASER, RESTORE }

    class EditSession(val restoreSource: Bitmap, private val autoResult: Bitmap) {

        private class Stroke(val tool: BrushTool, val radius: Float, val points: ArrayList<FloatArray>)

        val working: Bitmap = autoResult.copy(Bitmap.Config.ARGB_8888, true)
        private val canvas = Canvas(working)
        private val strokes = ArrayList<Stroke>()
        private val redoStack = ArrayList<Stroke>()
        private var current: Stroke? = null

        private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val restorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(restoreSource, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val canUndo get() = strokes.isNotEmpty()
        val canRedo get() = redoStack.isNotEmpty()

        fun begin(tool: BrushTool, x: Float, y: Float, radius: Float) {
            val s = Stroke(tool, radius, arrayListOf(floatArrayOf(x, y)))
            current = s
            redoStack.clear()
            drawSegment(s, x, y, x, y)
        }

        fun move(x: Float, y: Float) {
            val s = current ?: return
            val last = s.points[s.points.size - 1]
            s.points += floatArrayOf(x, y)
            drawSegment(s, last[0], last[1], x, y)
        }

        fun end() {
            current?.let { strokes += it }
            current = null
        }

        fun undo(): Boolean {
            if (strokes.isEmpty()) return false
            redoStack += strokes.removeAt(strokes.size - 1)
            replay()
            return true
        }

        fun redo(): Boolean {
            if (redoStack.isEmpty()) return false
            val s = redoStack.removeAt(redoStack.size - 1)
            strokes += s
            drawStroke(s)
            return true
        }

        private fun paintFor(s: Stroke): Paint =
            (if (s.tool == BrushTool.ERASER) eraserPaint else restorePaint).also { it.strokeWidth = s.radius * 2f }

        private fun drawSegment(s: Stroke, x0: Float, y0: Float, x1: Float, y1: Float) {
            val p = paintFor(s)
            if (x0 == x1 && y0 == y1) canvas.drawPoint(x0, y0, p) else canvas.drawLine(x0, y0, x1, y1, p)
        }

        private fun drawStroke(s: Stroke) {
            val p = paintFor(s)
            val pts = s.points
            if (pts.size == 1) {
                canvas.drawPoint(pts[0][0], pts[0][1], p)
            } else {
                for (i in 1 until pts.size) {
                    canvas.drawLine(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1], p)
                }
            }
        }

        private fun replay() {
            canvas.drawBitmap(autoResult, 0f, 0f, null)
            strokes.forEach { drawStroke(it) }
        }

        /** 导出最终结果（新位图） */
        fun result(): Bitmap = working.copy(Bitmap.Config.ARGB_8888, false)

        fun release() {
            if (!working.isRecycled) working.recycle()
            if (!autoResult.isRecycled) autoResult.recycle()
            if (!restoreSource.isRecycled) restoreSource.recycle()
        }
    }
}
