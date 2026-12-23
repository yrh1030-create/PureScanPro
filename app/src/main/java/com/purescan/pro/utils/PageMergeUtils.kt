package com.purescan.pro.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 证件类型及其真实物理尺寸（毫米） */
enum class CardType(val label: String, val widthMm: Float, val heightMm: Float, val frontLabel: String, val backLabel: String) {
    ID_CARD("身份证", 85.6f, 54f, "正面（人像面）", "反面（国徽面）"),
    DRIVER_LICENSE("驾驶证", 88f, 60f, "正本（主页）", "副本"),
    PASSPORT("护照", 125f, 88f, "资料页", "签名/其他页"),
    GENERIC("A4 通用双面证件/资格证", 0f, 0f, "正面", "反面");

    /** 宽高比（0 表示不限定） */
    val aspect: Float get() = if (heightMm > 0f) widthMm / heightMm else 0f
}

/**
 * 拼页工具：
 *  - 证件正反面按真实物理比例 1:1 合拼到同一张 A4；
 *  - 2 / 4 张发票、凭证、小票拼一页 A4；
 *  - 半透明斜向防盗水印。
 */
object PageMergeUtils {

    const val A4_W_MM = 210f
    const val A4_H_MM = 297f

    fun mmToPx(mm: Float, dpi: Int) = mm / 25.4f * dpi

    fun a4Size(dpi: Int): Pair<Int, Int> = mmToPx(A4_W_MM, dpi).roundToInt() to mmToPx(A4_H_MM, dpi).roundToInt()

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /**
     * 证件正反面合拼。front/back 为 null 时绘制占位框。
     */
    fun mergeCard(front: Bitmap?, back: Bitmap?, type: CardType, dpi: Int, watermark: String?): Bitmap {
        val (w, h) = a4Size(dpi)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val rects: List<RectF>
        if (type.aspect > 0f) {
            // 按真实毫米尺寸 1:1 排版，两张居中，间距 15mm
            val cw = mmToPx(type.widthMm, dpi)
            val ch = mmToPx(type.heightMm, dpi)
            val gap = mmToPx(15f, dpi)
            val total = ch * 2 + gap
            val top = (h - total) / 2f - mmToPx(10f, dpi)
            val left = (w - cw) / 2f
            rects = listOf(
                RectF(left, top, left + cw, top + ch),
                RectF(left, top + ch + gap, left + cw, top + ch * 2 + gap)
            )
        } else {
            // 通用证件：上下两个半页区域内等比适配
            val m = mmToPx(12f, dpi)
            val gap = mmToPx(8f, dpi)
            val cellH = (h - 2 * m - gap) / 2f
            rects = listOf(
                RectF(m, m, w - m, m + cellH),
                RectF(m, m + cellH + gap, w - m, h - m)
            )
        }
        listOf(front, back).forEachIndexed { i, b ->
            val r = rects[i]
            if (b == null) drawPlaceholder(canvas, r, if (i == 0) type.frontLabel else type.backLabel, dpi)
            else {
                val fill = type.aspect > 0f && aspectClose(b, r)
                drawImageInRect(canvas, b, r, fill = fill, autoRotate = true)
            }
        }
        if (!watermark.isNullOrBlank()) drawWatermark(canvas, w, h, watermark)
        return out
    }

    /**
     * 发票 / 凭证 / 小票拼页：perPage = 2（上下）或 4（2×2）。
     */
    fun mergeTiles(images: List<Bitmap?>, perPage: Int, dpi: Int, watermark: String?): Bitmap {
        val (w, h) = a4Size(dpi)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val m = mmToPx(8f, dpi)
        val gap = mmToPx(6f, dpi)
        val rects = ArrayList<RectF>()
        if (perPage <= 2) {
            val cellH = (h - 2 * m - gap) / 2f
            rects += RectF(m, m, w - m, m + cellH)
            rects += RectF(m, m + cellH + gap, w - m, h - m)
        } else {
            val cellW = (w - 2 * m - gap) / 2f
            val cellH = (h - 2 * m - gap) / 2f
            for (row in 0 until 2) for (col in 0 until 2) {
                val l = m + col * (cellW + gap)
                val t = m + row * (cellH + gap)
                rects += RectF(l, t, l + cellW, t + cellH)
            }
        }
        rects.forEachIndexed { i, r ->
            val b = images.getOrNull(i)
            if (b == null) drawPlaceholder(canvas, r, "第 ${i + 1} 张", dpi)
            else drawImageInRect(canvas, b, r, fill = false, autoRotate = true)
        }
        // 裁切虚线
        val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(190, 190, 190)
            style = Paint.Style.STROKE
            strokeWidth = max(1f, dpi / 100f)
            pathEffect = DashPathEffect(floatArrayOf(dpi / 10f, dpi / 15f), 0f)
        }
        canvas.drawLine(0f, h / 2f, w.toFloat(), h / 2f, dash)
        if (perPage > 2) canvas.drawLine(w / 2f, 0f, w / 2f, h.toFloat(), dash)
        if (!watermark.isNullOrBlank()) drawWatermark(canvas, w, h, watermark)
        return out
    }

    private fun aspectClose(b: Bitmap, r: RectF): Boolean {
        val ia = max(b.width, b.height).toFloat() / min(b.width, b.height)
        val ra = max(r.width(), r.height()) / min(r.width(), r.height())
        return abs(ia - ra) / ra < 0.12f
    }

    /** 将位图放入矩形：fill=true 居中裁切铺满，false 等比适配；autoRotate 时自动转 90° 以匹配方向 */
    fun drawImageInRect(canvas: Canvas, bmp: Bitmap, rect: RectF, fill: Boolean, autoRotate: Boolean) {
        val rotate = autoRotate &&
            ((bmp.width > bmp.height) != (rect.width() > rect.height())) &&
            bmp.width != bmp.height
        val iw = (if (rotate) bmp.height else bmp.width).toFloat()
        val ih = (if (rotate) bmp.width else bmp.height).toFloat()
        val s = if (fill) max(rect.width() / iw, rect.height() / ih) else min(rect.width() / iw, rect.height() / ih)
        val m = Matrix()
        m.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
        if (rotate) m.postRotate(90f)
        m.postScale(s, s)
        m.postTranslate(rect.centerX(), rect.centerY())
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawBitmap(bmp, m, bitmapPaint)
        canvas.restore()
    }

    private fun drawPlaceholder(canvas: Canvas, r: RectF, label: String, dpi: Int) {
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(170, 180, 195)
            style = Paint.Style.STROKE
            strokeWidth = max(1f, dpi / 60f)
            pathEffect = DashPathEffect(floatArrayOf(dpi / 8f, dpi / 12f), 0f)
        }
        canvas.drawRoundRect(r, dpi / 15f, dpi / 15f, border)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(150, 160, 175)
            textSize = dpi / 5f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(label, r.centerX(), r.centerY() + tp.textSize / 3f, tp)
    }

    /** 半透明斜向平铺防盗水印 */
    fun drawWatermark(canvas: Canvas, w: Int, h: Int, text: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(70, 110, 110, 110)
            textSize = w / 26f
            typeface = Typeface.DEFAULT_BOLD
        }
        val tw = paint.measureText(text)
        val stepX = tw + w * 0.12f
        val stepY = paint.textSize * 5.5f
        val diag = hypot(w.toFloat(), h.toFloat())
        canvas.save()
        canvas.rotate(-30f, w / 2f, h / 2f)
        var y = h / 2f - diag / 2f
        var row = 0
        while (y < h / 2f + diag / 2f) {
            var x = w / 2f - diag / 2f + if (row % 2 == 1) stepX / 2f else 0f
            while (x < w / 2f + diag / 2f) {
                canvas.drawText(text, x, y, paint)
                x += stepX
            }
            y += stepY
            row++
        }
        canvas.restore()
    }
}
