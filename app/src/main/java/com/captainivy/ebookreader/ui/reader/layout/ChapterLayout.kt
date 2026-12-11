package com.captainivy.ebookreader.ui.reader.layout

import android.graphics.Bitmap
import android.text.StaticLayout
import com.captainivy.ebookreader.data.epub.Block
import com.captainivy.ebookreader.data.epub.MathBlock
import com.captainivy.ebookreader.data.epub.TableBlock
import com.captainivy.ebookreader.data.epub.TextBlock

class PlacedItem(
    val blockIndex: Int,
    /**
     * 文本块为起始行号；表格块为起始行（表格行）序号。
     * 其它块为 0。
     */
    val startLine: Int,
    /**
     * 文本块为结束行号（不含）；表格块为结束行（表格行）序号（不含）。
     */
    val endLine: Int,
    val top: Int,
    val height: Int,
    val xOffset: Int,
    val drawWidth: Int,
    val drawHeight: Int
)

class Page(val items: List<PlacedItem>)

/** 表格单行的排版结果（单元格 StaticLayout + 行高 + 表格内字符偏移） */
class TableRowLayout(
    val cells: List<StaticLayout>,
    val height: Int,
    /** 相对表格块起点的字符偏移 */
    val charStart: Int,
    /** 本行纯文本字符数（与 [TableBlock.plainText] 的行一致） */
    val charCount: Int
)

/** 表格排版数据：列宽、单元格内边距、表头行数与逐行内容 */
class TableLayoutData(
    val columnWidths: IntArray,
    val cellPadding: Int,
    val headerRows: Int,
    val rows: List<TableRowLayout>
)

/** 独立公式排版数据：优先绘制位图，渲染失败时回退到 LaTeX 源码文本 */
class MathLayoutData(
    val bitmap: Bitmap?,
    val fallbackLayout: StaticLayout?,
    val drawWidth: Int,
    val drawHeight: Int
)

/**
 * 一章排版结果：分页 + 每块 StaticLayout + 字符偏移映射。
 */
class ChapterLayout(
    val blocks: List<Block>,
    val layouts: Array<StaticLayout?>,
    val tables: Array<TableLayoutData?>,
    val math: Array<MathLayoutData?>,
    val pages: List<Page>,
    val width: Int,
    val height: Int
) {

    /** 每个块的起始字符偏移（表格按纯文本计；图片等其它块计 0） */
    private val blockOffsets: IntArray = IntArray(blocks.size).also { arr ->
        var acc = 0
        blocks.forEachIndexed { i, b ->
            arr[i] = acc
            acc += charLength(b)
        }
    }

    val pageCount: Int get() = pages.size

    /** 块的起始字符偏移（图片等非文本块返回其所在位置偏移） */
    fun blockOffset(index: Int): Int = blockOffsets.getOrElse(index) { 0 }

    /** 字符偏移 -> 页码 */
    fun pageForOffset(offset: Int): Int {
        if (pages.isEmpty()) return 0
        var blockIndex = -1
        for (i in blocks.indices) {
            if (offset < blockOffsets[i] + charLength(blocks[i])) {
                blockIndex = i
                break
            }
        }
        if (blockIndex < 0) return pages.size - 1

        val block = blocks[blockIndex]
        if (block is TextBlock) {
            val layout = layouts[blockIndex] ?: return pages.size - 1
            val local = (offset - blockOffsets[blockIndex])
                .coerceIn(0, (layout.text.length - 1).coerceAtLeast(0))
            val line = layout.getLineForOffset(local)
            for (pi in pages.indices) {
                for (item in pages[pi].items) {
                    if (item.blockIndex == blockIndex && line >= item.startLine && line < item.endLine) {
                        return pi
                    }
                }
            }
            return pages.size - 1
        }

        if (block is TableBlock) {
            val table = tables.getOrNull(blockIndex) ?: return pages.size - 1
            val local = offset - blockOffsets[blockIndex]
            val row = table.rows.indexOfLast { it.charStart <= local }.coerceAtLeast(0)
            for (pi in pages.indices) {
                for (item in pages[pi].items) {
                    if (item.blockIndex == blockIndex && row >= item.startLine && row < item.endLine) {
                        return pi
                    }
                }
            }
            return pages.size - 1
        }

        // 图片等无字符块：定位到该块所在页
        for (pi in pages.indices) {
            for (item in pages[pi].items) {
                if (item.blockIndex == blockIndex) return pi
            }
        }
        return pages.size - 1
    }

    /** 页码起始字符偏移 */
    fun offsetForPage(pageIndex: Int): Int {
        if (pages.isEmpty()) return 0
        val page = pages[pageIndex.coerceIn(0, pages.size - 1)]
        val item = page.items.firstOrNull() ?: return 0
        return when (blocks[item.blockIndex]) {
            is TextBlock -> {
                blockOffsets[item.blockIndex] +
                    (layouts[item.blockIndex]?.getLineStart(item.startLine) ?: 0)
            }
            is TableBlock -> {
                val table = tables.getOrNull(item.blockIndex)
                val row = table?.rows?.getOrNull(item.startLine)
                blockOffsets[item.blockIndex] + (row?.charStart ?: 0)
            }
            else -> blockOffsets[item.blockIndex]
        }
    }

    private fun charLength(block: Block): Int = when (block) {
        is TextBlock -> block.text.length
        is TableBlock -> block.charCount
        is MathBlock -> block.charCount
        else -> 0
    }
}
