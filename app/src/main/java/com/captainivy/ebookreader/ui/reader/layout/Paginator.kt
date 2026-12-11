package com.captainivy.ebookreader.ui.reader.layout

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import com.captainivy.ebookreader.data.epub.Block
import com.captainivy.ebookreader.data.epub.HorizontalRuleBlock
import com.captainivy.ebookreader.data.epub.ImageBlock
import com.captainivy.ebookreader.data.epub.MathBlock
import com.captainivy.ebookreader.data.epub.MathSpan
import com.captainivy.ebookreader.data.epub.TableBlock
import com.captainivy.ebookreader.data.epub.TextAlign
import com.captainivy.ebookreader.data.epub.TextBlock
import com.captainivy.ebookreader.data.epub.TextStyle

class LayoutConfig(
    val typeface: Typeface,
    val textSizePx: Float,
    val lineSpacingMultiplier: Float,
    val paragraphSpacingPx: Int,
    val width: Int,
    val height: Int,
    val indentFirstLine: Boolean = false,
    val justify: Boolean = false,
    val textColor: Int = Color.BLACK
)

/**
 * 把章节块序列按给定版式切分为页。支持富文本、图片与分隔线。
 */
class Paginator {

    /** 跨章节复用公式位图缓存，排版在后台线程完成 */
    private val mathRenderer = LatexMathRenderer()

    fun paginate(blocks: List<Block>, config: LayoutConfig): ChapterLayout {
        val width = config.width.coerceAtLeast(1)
        val height = config.height.coerceAtLeast(1)

        val layouts = arrayOfNulls<StaticLayout>(blocks.size)
        val tables = arrayOfNulls<TableLayoutData>(blocks.size)
        val math = arrayOfNulls<MathLayoutData>(blocks.size)

        blocks.forEachIndexed { i, block ->
            when (block) {
                is TextBlock -> layouts[i] = buildTextLayout(block, config, width)
                is TableBlock -> tables[i] = buildTableLayout(block, config, width)
                is MathBlock -> math[i] = buildMathLayout(block, config, width)
                else -> Unit
            }
        }

        val pages = ArrayList<Page>()
        var current = ArrayList<PlacedItem>()
        var used = 0

        fun newPage() {
            if (current.isNotEmpty()) pages.add(Page(current))
            current = ArrayList()
            used = 0
        }

        blocks.forEachIndexed { bi, block ->
            when (block) {
                is TextBlock -> {
                    val layout = layouts[bi]!!
                    val total = layout.lineCount
                    val spacing = paragraphSpacingFor(block.style, config)
                    var line = 0
                    var firstChunk = true
                    while (line < total) {
                        val extraTop = if (firstChunk && current.isNotEmpty()) spacing else 0
                        val avail = height - used - extraTop
                        val base = layout.getLineTop(line)
                        var l = line
                        while (l < total) {
                            val h = layout.getLineBottom(l) - base
                            if (h > avail) break
                            l++
                        }
                        // 当前页连一行都放不下时，换到新页重排，避免正文溢出到页脚进度区
                        if (l == line) {
                            if (current.isNotEmpty()) {
                                newPage()
                                continue
                            }
                            // 整页高度仍放不下一行（极端字号）：强制放置一行以免死循环
                            l = line + 1
                        }
                        val startTop = used + extraTop
                        val blockH = layout.getLineBottom(l - 1) - base
                        current.add(
                            PlacedItem(bi, line, l, startTop, blockH, 0, layout.width, blockH)
                        )
                        used = startTop + blockH
                        line = l
                        firstChunk = false
                        if (line < total) newPage()
                    }
                }
                is ImageBlock -> {
                    var dw = block.width
                    var dh = block.height
                    if (dw <= 0 || dh <= 0) return@forEachIndexed
                    if (dw > width) {
                        dh = dh * width / dw
                        dw = width
                    }
                    if (dh > height) {
                        dw = dw * height / dh
                        dh = height
                    }
                    val spacing = if (current.isNotEmpty()) config.paragraphSpacingPx else 0
                    if (used + spacing + dh > height && current.isNotEmpty()) newPage()
                    val top = used + (if (current.isEmpty()) 0 else config.paragraphSpacingPx)
                    val x = (width - dw) / 2
                    current.add(PlacedItem(bi, 0, 0, top, dh, x, dw, dh))
                    used = top + dh
                }
                is HorizontalRuleBlock -> {
                    val ruleH = (config.textSizePx * 1.4f).toInt().coerceAtLeast(8)
                    val spacing = if (current.isNotEmpty()) config.paragraphSpacingPx else 0
                    if (used + spacing + ruleH > height && current.isNotEmpty()) newPage()
                    val top = used + spacing
                    current.add(PlacedItem(bi, 0, 0, top, ruleH, 0, width, ruleH))
                    used = top + ruleH
                }
                is TableBlock -> {
                    val table = tables[bi] ?: return@forEachIndexed
                    var row = 0
                    while (row < table.rows.size) {
                        val spacing = if (row == 0 && current.isNotEmpty()) {
                            config.paragraphSpacingPx
                        } else {
                            0
                        }
                        val avail = height - used - spacing
                        var end = row
                        var blockH = 0
                        while (end < table.rows.size) {
                            val rowH = table.rows[end].height
                            if (blockH + rowH > avail) break
                            blockH += rowH
                            end++
                        }
                        // 单行也放不下时换页；整页仍放不下则强制放置该行，避免死循环
                        if (end == row) {
                            if (current.isNotEmpty()) {
                                newPage()
                                continue
                            }
                            end = row + 1
                            blockH = table.rows[row].height
                        }
                        val top = used + spacing
                        current.add(PlacedItem(bi, row, end, top, blockH, 0, width, blockH))
                        used = top + blockH
                        row = end
                        if (row < table.rows.size) newPage()
                    }
                }
                is MathBlock -> {
                    val data = math[bi] ?: return@forEachIndexed
                    var spacing = if (current.isNotEmpty()) config.paragraphSpacingPx else 0
                    if (used + spacing + data.drawHeight > height && current.isNotEmpty()) {
                        newPage()
                        spacing = 0
                    }
                    val top = used + spacing
                    val x = ((width - data.drawWidth) / 2).coerceAtLeast(0)
                    current.add(
                        PlacedItem(bi, 0, 0, top, data.drawHeight, x, data.drawWidth, data.drawHeight)
                    )
                    used = top + data.drawHeight
                }
            }
        }
        if (current.isNotEmpty()) pages.add(Page(current))
        if (pages.isEmpty()) pages.add(Page(emptyList()))

        return ChapterLayout(blocks, layouts, tables, math, pages, width, height)
    }

    // Layout.JUSTIFICATION_MODE_INTER_WORD 是 API 26 起 StaticLayout.Builder.setJustificationMode
    // 的合法取值；新版 lint 的签名库只认 API 29 的 LineBreaker 常量，属误报。
    @SuppressLint("WrongConstant")
    private fun buildTextLayout(block: TextBlock, config: LayoutConfig, width: Int): StaticLayout {
        val size = config.textSizePx * scaleFor(block.style)
        val typeface = if (block.style in HEADING_STYLES) {
            Typeface.create(config.typeface, Typeface.BOLD)
        } else {
            config.typeface
        }
        val paint = TextPaint().apply {
            isAntiAlias = true
            this.typeface = typeface
            textSize = size
            color = config.textColor
        }

        val text = SpannableStringBuilder(block.text)
        replaceMathSpans(text, size, config, width)
        leadingMarginFor(block, size, config)?.let {
            text.setSpan(it, 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        val alignment = alignmentFor(block.style, block.align)
        val justify = config.justify && block.style == TextStyle.NORMAL

        return buildStaticLayout(text, paint, width, config, alignment, justify)
    }

    /** 把行内公式占位 span 替换为渲染好的位图 span；失败时保留 LaTeX 源码文本 */
    private fun replaceMathSpans(
        text: SpannableStringBuilder,
        size: Float,
        config: LayoutConfig,
        maxWidth: Int
    ) {
        val spans = text.getSpans(0, text.length, MathSpan::class.java)
        for (span in spans) {
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            text.removeSpan(span)
            if (start < 0 || end <= start) continue
            val bitmap = mathRenderer.render(span.latex, size, config.textColor, maxWidth) ?: continue
            text.setSpan(
                LatexSpan(bitmap),
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    /** 独立公式：优先居中绘制位图，失败时回退为居中的 LaTeX 源码 */
    private fun buildMathLayout(
        block: MathBlock,
        config: LayoutConfig,
        width: Int
    ): MathLayoutData {
        val size = config.textSizePx * DISPLAY_MATH_SCALE
        val bitmap = mathRenderer.render(block.latex, size, config.textColor, width)
        if (bitmap != null) {
            val scale = minOf(
                1f,
                config.height.toFloat() / bitmap.height.coerceAtLeast(1)
            )
            val drawWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val drawHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
            return MathLayoutData(bitmap, null, drawWidth, drawHeight)
        }

        val paint = TextPaint().apply {
            isAntiAlias = true
            typeface = config.typeface
            textSize = size
            color = config.textColor
        }
        val layout = buildStaticLayout(
            SpannableStringBuilder(block.latex),
            paint,
            width,
            config,
            Layout.Alignment.ALIGN_CENTER,
            justify = false
        )
        return MathLayoutData(null, layout, width, layout.height.coerceAtLeast(1))
    }

    /** 表格排版：等宽列 + 单元格文字换行，行高取该行最高单元格 */
    private fun buildTableLayout(
        block: TableBlock,
        config: LayoutConfig,
        width: Int
    ): TableLayoutData? {
        val columns = block.rows.maxOfOrNull { it.size } ?: 0
        if (columns <= 0) return null

        val size = (config.textSizePx * TABLE_TEXT_SCALE).coerceAtLeast(1f)
        val padding = (size * 0.45f).toInt().coerceAtLeast(4)
        val baseWidth = (width / columns).coerceAtLeast(1)
        val columnWidths = IntArray(columns) { index ->
            if (index == columns - 1) width - baseWidth * (columns - 1) else baseWidth
        }

        val rows = ArrayList<TableRowLayout>(block.rows.size)
        var charStart = 0
        block.rows.forEachIndexed { rowIndex, cells ->
            val header = rowIndex < block.headerRows
            val cellLayouts = ArrayList<StaticLayout>(columns)
            var contentHeight = 0
            for (column in 0 until columns) {
                val text = cells.getOrElse(column) { "" }
                val cellWidth = (columnWidths[column] - padding * 2).coerceAtLeast(1)
                val layout = buildCellLayout(text, header, size, cellWidth, config)
                cellLayouts.add(layout)
                contentHeight = maxOf(contentHeight, layout.height)
            }
            val rowTextLength = (0 until columns)
                .sumOf { column -> cells.getOrElse(column) { "" }.length } + (columns - 1)
            rows.add(
                TableRowLayout(
                    cells = cellLayouts,
                    height = contentHeight + padding * 2,
                    charStart = charStart,
                    charCount = rowTextLength
                )
            )
            charStart += rowTextLength + 1
        }

        return TableLayoutData(
            columnWidths = columnWidths,
            cellPadding = padding,
            headerRows = block.headerRows.coerceIn(0, rows.size),
            rows = rows
        )
    }

    private fun buildCellLayout(
        text: String,
        header: Boolean,
        size: Float,
        width: Int,
        config: LayoutConfig
    ): StaticLayout {
        val paint = TextPaint().apply {
            isAntiAlias = true
            typeface = if (header) {
                Typeface.create(config.typeface, Typeface.BOLD)
            } else {
                config.typeface
            }
            textSize = size
            color = config.textColor
        }
        return buildStaticLayout(
            SpannableStringBuilder(text),
            paint,
            width,
            config,
            Layout.Alignment.ALIGN_NORMAL,
            justify = false
        )
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        config: LayoutConfig,
        alignment: Layout.Alignment,
        justify: Boolean
    ): StaticLayout {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val builder = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                .setAlignment(alignment)
                .setLineSpacing(0f, config.lineSpacingMultiplier)
                .setIncludePad(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && justify) {
                builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
            }
            builder.build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(
                text,
                paint,
                width.coerceAtLeast(1),
                alignment,
                config.lineSpacingMultiplier,
                0f,
                false
            )
        }
    }

    private fun leadingMarginFor(
        block: TextBlock,
        size: Float,
        config: LayoutConfig
    ): LeadingMarginSpan? = when (block.style) {
        TextStyle.NORMAL ->
            if (config.indentFirstLine) {
                LeadingMarginSpan.Standard((config.textSizePx * 2f).toInt(), 0)
            } else {
                null
            }
        TextStyle.LIST -> LeadingMarginSpan.Standard(0, (size * 1.2f).toInt())
        TextStyle.QUOTE -> LeadingMarginSpan.Standard(size.toInt(), size.toInt())
        TextStyle.CODE -> LeadingMarginSpan.Standard((size * 0.8f).toInt(), (size * 0.8f).toInt())
        else -> null
    }

    private fun alignmentFor(style: TextStyle, align: TextAlign): Layout.Alignment = when {
        style == TextStyle.CAPTION -> Layout.Alignment.ALIGN_CENTER
        align == TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
        align == TextAlign.END -> Layout.Alignment.ALIGN_OPPOSITE
        style == TextStyle.H1 || style == TextStyle.H2 -> Layout.Alignment.ALIGN_CENTER
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    /** 多级标题用逐级递减的字号加以区分 */
    private fun scaleFor(style: TextStyle): Float = when (style) {
        TextStyle.H1 -> 1.9f
        TextStyle.H2 -> 1.62f
        TextStyle.H3 -> 1.4f
        TextStyle.H4 -> 1.24f
        TextStyle.H5 -> 1.12f
        TextStyle.H6 -> 1.0f
        TextStyle.CODE -> 0.9f
        TextStyle.CAPTION -> 0.82f
        else -> 1.0f
    }

    private fun paragraphSpacingFor(style: TextStyle, config: LayoutConfig): Int {
        val base = config.paragraphSpacingPx
        return when (style) {
            TextStyle.H1, TextStyle.H2, TextStyle.H3, TextStyle.H4, TextStyle.H5, TextStyle.H6 ->
                base + (config.textSizePx * 0.5f).toInt()
            TextStyle.LIST -> base / 2
            TextStyle.CAPTION -> base / 2
            else -> base
        }
    }

    companion object {
        /** 表格字号相对正文的缩放，保证多列内容可读且能放下 */
        private const val TABLE_TEXT_SCALE = 0.92f

        /** 独立公式相对正文的缩放 */
        private const val DISPLAY_MATH_SCALE = 1.1f

        private val HEADING_STYLES = setOf(
            TextStyle.H1, TextStyle.H2, TextStyle.H3,
            TextStyle.H4, TextStyle.H5, TextStyle.H6
        )
    }
}
