package com.captainivy.ebookreader.data.markdown

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface

/**
 * 为没有封面图的 Markdown 电子书生成简易封面：
 * 纸质底色 + 边框 + 居中书名 + 作者 + 格式标识，与阅读器内自动生成的首页风格一致。
 */
object MarkdownCoverRenderer {

    private const val WIDTH = 400
    private const val HEIGHT = 600
    private const val MAX_TITLE_LINES = 4

    private const val BACKGROUND = 0xFFF5F1E6.toInt()
    private const val TEXT = 0xFF24211C.toInt()
    private const val MUTED = 0xFF6B6557.toInt()
    private const val BORDER = 0xFFCFC8B8.toInt()

    fun render(title: String, author: String): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = BORDER
        }
        val inset = 24f
        canvas.drawRect(inset, inset, WIDTH - inset, HEIGHT - inset, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textSize = 19f
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textSize = 15f
            typeface = Typeface.DEFAULT
            textAlign = Paint.Align.CENTER
        }

        val maxTextWidth = WIDTH - 2 * 64f
        val titleLines = wrapText(title.ifBlank { "未命名" }, titlePaint, maxTextWidth, MAX_TITLE_LINES)
        val lineHeight = titlePaint.textSize * 1.35f
        val titleBlockHeight = titleLines.size * lineHeight

        var baseline = HEIGHT * 0.30f - titleBlockHeight / 2f + titlePaint.textSize
        for (line in titleLines) {
            canvas.drawText(line, WIDTH / 2f, baseline, titlePaint)
            baseline += lineHeight
        }

        if (author.isNotBlank()) {
            canvas.drawText(
                ellipsize(author, authorPaint, maxTextWidth),
                WIDTH / 2f,
                baseline + 10f,
                authorPaint
            )
        }

        val dividerY = HEIGHT * 0.72f
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.5f
            color = BORDER
        }
        canvas.drawLine(WIDTH * 0.24f, dividerY, WIDTH * 0.76f, dividerY, dividerPaint)
        canvas.drawText("Markdown 电子书", WIDTH / 2f, dividerY + 34f, labelPaint)

        return bitmap
    }

    /** 按像素宽度逐字折行，超过 [maxLines] 时在末行加省略号 */
    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val chars = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = ArrayList<String>()
        val current = StringBuilder()
        var index = 0
        while (index < chars.length && lines.size < maxLines) {
            val ch = chars[index]
            if (ch == '\n') {
                lines.add(current.toString().trim())
                current.setLength(0)
                index++
                continue
            }
            current.append(ch)
            if (current.length > 1 && paint.measureText(current.toString()) > maxWidth) {
                // 当前行放不下：回退该字符，换行后重新处理
                current.deleteCharAt(current.length - 1)
                lines.add(current.toString().trim())
                current.setLength(0)
            } else {
                index++
            }
        }
        if (lines.size < maxLines && current.isNotEmpty()) {
            lines.add(current.toString().trim())
        }
        val truncated = index < chars.length
        val result = lines.filter { it.isNotEmpty() }.toMutableList()
        if (truncated && result.isNotEmpty()) {
            result[result.lastIndex] = ellipsize(result[result.lastIndex], paint, maxWidth)
        }
        return result.ifEmpty { listOf("未命名") }
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return if (end <= 0) "…" else text.substring(0, end) + "…"
    }
}
