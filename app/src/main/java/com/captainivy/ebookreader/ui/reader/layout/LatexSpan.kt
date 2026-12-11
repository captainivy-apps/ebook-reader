package com.captainivy.ebookreader.ui.reader.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan

/**
 * 行内公式 span：把预渲染的公式位图嵌入 StaticLayout 的文本行。
 *
 * 同时实现 [LineHeightSpan]，让含分式、根号等较高公式的行自动加高，
 * 避免与上一行文字重叠。
 */
class LatexSpan(
    private val bitmap: Bitmap,
    private val horizontalPadding: Int = 0
) : ReplacementSpan(), LineHeightSpan {

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        fm?.let(::applyMetrics)
        return bitmap.width + horizontalPadding * 2
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        baseline: Int,
        bottom: Int,
        paint: Paint
    ) {
        // top/bottom 是该行的绘制区间；公式在行内垂直居中，必要时等比缩小避免溢出。
        val available = (bottom - top).coerceAtLeast(1)
        val scale = minOf(1f, available.toFloat() / bitmap.height.coerceAtLeast(1))
        val width = bitmap.width * scale
        val height = bitmap.height * scale
        val left = x + horizontalPadding
        val topY = top + (available - height) / 2f
        canvas.drawBitmap(
            bitmap,
            null,
            RectF(left, topY, left + width, topY + height),
            null
        )
    }

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt
    ) {
        applyMetrics(fm)
    }

    private fun applyMetrics(fm: Paint.FontMetricsInt) {
        val needed = bitmap.height + VERTICAL_PADDING * 2
        val current = fm.descent - fm.ascent
        if (current < needed) {
            fm.ascent -= needed - current
        }
    }

    private companion object {
        const val VERTICAL_PADDING = 1
    }
}
