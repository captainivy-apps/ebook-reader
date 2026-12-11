package com.captainivy.ebookreader.data.math

/**
 * Markdown 数学公式语法处理（纯 JVM，便于单元测试）。
 *
 * 与参考项目 df-msg-center 的方案一致：
 * - 行内公式：`$...$`
 * - 独立公式：`$$...$$`（可跨行）
 * - 代码块与行内代码中的 `$` 不当作公式
 * - `\$` 表示普通美元符
 *
 * 由于 CommonMark 会吞掉 LaTeX 中的部分反斜杠（如 `\,`），
 * 解析 Markdown 前先把公式替换为占位 token，渲染/排版阶段再还原为 LaTeX 源码。
 * 真正的公式位图由 `LatexMathRenderer` 使用 JLaTeXMath 在本地生成。
 */
object MathSyntax {

    /** 转义美元符 `\$` 的占位符，避免被当成公式定界符。 */
    private const val ESCAPED_DOLLAR: Char = '\uE000'

    /** 公式 token 的首尾标记（Unicode 私用区，Markdown/HTML 会原样保留）。 */
    const val TOKEN_START: Char = '\uE100'
    const val TOKEN_END: Char = '\uE101'

    private const val KIND_INLINE = 'I'
    private const val KIND_DISPLAY = 'D'

    /** 一条公式：latex 为源码，display 表示是否独立成段。 */
    data class Formula(val latex: String, val display: Boolean)

    // ------------------------------------------------------------------ token

    /**
     * 编码为占位 token。换行与 token 标记在 LaTeX 中只作为空白处理，
     * 避免 token 被 CommonMark 拆成多个文本节点。
     */
    fun encode(latex: String, display: Boolean): String {
        val safe = latex
            .replace('\r', ' ')
            .replace('\n', ' ')
            .map { ch ->
                when (ch) {
                    TOKEN_START, TOKEN_END -> ' '
                    else -> ch
                }
            }
            .joinToString("")
        return buildString(safe.length + 3) {
            append(TOKEN_START)
            append(if (display) KIND_DISPLAY else KIND_INLINE)
            append(safe)
            append(TOKEN_END)
        }
    }

    /** 解析一个完整 token；格式不合法时返回 null。 */
    fun decodeToken(token: String): Formula? {
        if (token.length < 3 || token[0] != TOKEN_START || token[token.length - 1] != TOKEN_END) {
            return null
        }
        val kind = token[1]
        if (kind != KIND_INLINE && kind != KIND_DISPLAY) return null
        val latex = token.substring(2, token.length - 1)
        if (latex.isBlank()) return null
        return Formula(latex, kind == KIND_DISPLAY)
    }

    /** 去掉文本中的公式 token，还原为 LaTeX 源码（用于标题、表格单元格等纯文本场景）。 */
    fun plainText(text: CharSequence): String {
        if (text.isEmpty() || !text.contains(TOKEN_START)) return text.toString()
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (text[i] == TOKEN_START) {
                var end = i + 1
                while (end < text.length && text[end] != TOKEN_END) end++
                if (end < text.length) {
                    val formula = decodeToken(text.subSequence(i, end + 1).toString())
                    if (formula != null) {
                        out.append(formula.latex)
                        i = end + 1
                        continue
                    }
                }
            }
            out.append(text[i])
            i++
        }
        return out.toString()
    }

    /** 提取文本中的全部公式（主要供测试与调试使用）。 */
    fun formulasIn(text: CharSequence): List<Formula> {
        val out = ArrayList<Formula>()
        var i = 0
        while (i < text.length) {
            if (text[i] == TOKEN_START) {
                var end = i + 1
                while (end < text.length && text[end] != TOKEN_END) end++
                if (end < text.length) {
                    decodeToken(text.subSequence(i, end + 1).toString())?.let { out.add(it) }
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------- Markdown

    /** 把 Markdown 正文中的公式替换为 token，返回替换后的文本。 */
    fun embedMarkdown(markdown: String): String {
        if (!markdown.contains('$')) return markdown
        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val masked = maskEscapedDollars(normalized)
        val ranges = findMathRanges(masked, codeRanges(masked), includeBracketMath = false)
        if (ranges.isEmpty()) return unmask(masked)

        val out = StringBuilder(masked.length)
        var last = 0
        for (range in ranges) {
            out.append(masked, last, range.start)
            out.append(encode(range.latex, range.display))
            last = range.end
        }
        out.append(masked, last, masked.length)
        return unmask(out.toString())
    }

    /**
     * 扫描文本中的公式：
     * `$...$`、`$$...$$`；[includeBracketMath] 为 true 时也识别 `\(...\)` / `\[...\]`。
     * [skip] 中的区间（代码）会被跳过。
     */
    fun findMathRanges(
        text: CharSequence,
        skip: List<IntRange> = emptyList(),
        includeBracketMath: Boolean = true
    ): List<MathRange> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<MathRange>()
        var i = 0
        while (i < text.length) {
            val skipped = skip.firstOrNull { i >= it.first && i <= it.last }
            if (skipped != null) {
                i = skipped.last + 1
                continue
            }
            val c = text[i]
            if (c == '\\' && includeBracketMath && i + 1 < text.length) {
                val open = text[i + 1]
                if (open == '(' || open == '[') {
                    val close = if (open == '(') "\\)" else "\\]"
                    val end = text.indexOf(close, i + 2)
                    if (end > i + 2 && !intersects(skip, i + 2, end - 1)) {
                        val latex = unmask(text.subSequence(i + 2, end).toString()).trim()
                        if (latex.isNotEmpty()) {
                            out.add(MathRange(i, end + close.length, latex, open == '['))
                            i = end + close.length
                            continue
                        }
                    }
                }
                i += 2
                continue
            }
            if (c == '$') {
                if (i + 1 < text.length && text[i + 1] == '$') {
                    val end = text.indexOf("$$", i + 2)
                    if (end > i + 2 && !intersects(skip, i + 2, end - 1)) {
                        val latex = unmask(text.subSequence(i + 2, end).toString()).trim()
                        if (latex.isNotEmpty()) {
                            out.add(MathRange(i, end + 2, latex, display = true))
                            i = end + 2
                            continue
                        }
                    }
                    i += 2
                    continue
                }
                val end = findInlineClose(text, i + 1)
                if (end > i && !intersects(skip, i + 1, end - 1)) {
                    val latex = unmask(text.subSequence(i + 1, end).toString()).trim()
                    if (latex.isNotEmpty()) {
                        out.add(MathRange(i, end + 1, latex, display = false))
                        i = end + 1
                        continue
                    }
                }
                i++
                continue
            }
            i++
        }
        return out
    }

    /** 文档中的一段公式；[start, end) 是包含定界符的原文范围。 */
    data class MathRange(val start: Int, val end: Int, val latex: String, val display: Boolean)

    // ---------------------------------------------------------- 代码块保护

    private fun intersects(skip: List<IntRange>, from: Int, to: Int): Boolean =
        skip.any { it.first <= to && it.last >= from }

    /** 代码区间：围栏代码块 + 行内代码，供公式扫描跳过。 */
    private fun codeRanges(source: String): List<IntRange> {
        val fences = fencedRanges(source)
        return (fences + inlineCodeRanges(source, fences)).sortedBy { it.first }
    }

    private fun fencedRanges(source: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var offset = 0
        var openFence: String? = null
        var blockStart = 0
        while (true) {
            val newline = source.indexOf('\n', offset)
            val lineEnd = if (newline < 0) source.length else newline
            val line = source.substring(offset, lineEnd)
            val trimmed = line.trimStart(' ', '\t')
            val fence = openFence
            if (fence == null) {
                val indent = line.length - trimmed.length
                val open = if (indent <= 3) fenceOpen(trimmed) else null
                if (open != null) {
                    openFence = open
                    blockStart = offset
                }
            } else if (isFenceClose(trimmed, fence)) {
                ranges.add(blockStart until lineEnd)
                openFence = null
            }
            if (newline < 0) break
            offset = newline + 1
        }
        if (openFence != null) ranges.add(blockStart until source.length)
        return ranges
    }

    private fun inlineCodeRanges(source: String, fences: List<IntRange>): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var i = 0
        var fenceIndex = 0
        while (i < source.length) {
            while (fenceIndex < fences.size && fences[fenceIndex].last < i) fenceIndex++
            val fence = fences.getOrNull(fenceIndex)
            if (fence != null && i >= fence.first) {
                i = fence.last + 1
                continue
            }
            if (source[i] != '`') {
                i++
                continue
            }
            var ticks = 1
            while (i + ticks < source.length && source[i + ticks] == '`') ticks++
            val delimiter = "`".repeat(ticks)
            val close = source.indexOf(delimiter, i + ticks)
            if (close < 0) {
                i += ticks
                continue
            }
            val end = close + ticks - 1
            // 反引号串跨界到围栏内时不当成行内代码，避免吞掉正文。
            if (fences.any { it.first > i && it.first <= end }) {
                i = end + 1
                continue
            }
            ranges.add(i..end)
            i = end + 1
        }
        return ranges
    }

    /** 保护代码块以外的 `\$`。 */
    private fun maskEscapedDollars(source: String): String {
        if (!source.contains("\\$")) return source
        val out = StringBuilder(source.length)
        var fence: String? = null
        val lines = source.split('\n')
        lines.forEachIndexed { index, line ->
            val trimmed = line.trimStart(' ', '\t')
            when {
                fence != null -> {
                    out.append(line)
                    if (isFenceClose(trimmed, fence!!)) fence = null
                }
                else -> {
                    val indent = line.length - trimmed.length
                    val open = if (indent <= 3) fenceOpen(trimmed) else null
                    if (open != null) {
                        fence = open
                        out.append(line)
                    } else {
                        out.append(maskLineOutsideCode(line))
                    }
                }
            }
            if (index < lines.lastIndex) out.append('\n')
        }
        return out.toString()
    }

    private fun unmask(text: String): String = text.replace(ESCAPED_DOLLAR, '$')

    private fun maskLineOutsideCode(line: String): String {
        if (!line.contains("\\$") && !line.contains('`')) return line
        val out = StringBuilder(line.length)
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '`') {
                var n = 1
                while (i + n < line.length && line[i + n] == '`') n++
                val ticks = "`".repeat(n)
                val close = line.indexOf(ticks, i + n)
                if (close >= 0) {
                    out.append(line, i, close + n)
                    i = close + n
                    continue
                }
                out.append(line, i, line.length)
                return out.toString()
            }
            if (c == '\\' && i + 1 < line.length && line[i + 1] == '$') {
                out.append(ESCAPED_DOLLAR)
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun fenceOpen(trimmed: String): String? {
        for (ch in listOf('`', '~')) {
            var n = 0
            while (n < trimmed.length && trimmed[n] == ch) n++
            if (n >= 3) return ch.toString().repeat(n)
        }
        return null
    }

    private fun isFenceClose(trimmed: String, fence: String): Boolean =
        trimmed.startsWith(fence) && trimmed.substring(fence.length).trim().isEmpty()

    /**
     * 行内公式闭合判断：开符号后不能紧跟空白或 `$`，闭符号前不能是空白，
     * 公式内不允许换行；这样“价格 $5 和 $10”不会被误判。
     */
    private fun findInlineClose(text: CharSequence, from: Int): Int {
        if (from >= text.length) return -1
        if (text[from].isWhitespace() || text[from] == '$') return -1

        var j = from
        while (j < text.length) {
            when (text[j]) {
                '\n' -> return -1
                '\\' -> {
                    j += 2
                    continue
                }
                '$' -> {
                    if (text[j - 1].isWhitespace()) return -1
                    if (j + 1 < text.length && text[j + 1] == '$') return -1
                    return j
                }
            }
            j++
        }
        return -1
    }
}
