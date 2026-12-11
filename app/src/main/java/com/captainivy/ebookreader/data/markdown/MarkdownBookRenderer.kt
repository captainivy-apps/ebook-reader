package com.captainivy.ebookreader.data.markdown

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import com.captainivy.ebookreader.data.math.MathSyntax
import org.commonmark.node.Code
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.AttributeProvider
import org.commonmark.renderer.html.AttributeProviderContext
import org.commonmark.renderer.html.AttributeProviderFactory
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** 渲染后的 Markdown 章节（xhtml 为可直接交给阅读器排版的完整 HTML） */
data class MarkdownChapter(val title: String, val xhtml: String)

/** 按标题级别生成的目录项，level 从 0 开始，chapterIndex 为章节序号 */
data class MarkdownTocEntry(
    val title: String,
    val level: Int,
    val chapterIndex: Int,
    val anchor: String?
)

/** Markdown 渲染结果：元数据、分章内容与树状目录 */
data class MarkdownBook(
    val title: String,
    val author: String,
    val chapters: List<MarkdownChapter>,
    val toc: List<MarkdownTocEntry>
)

/**
 * 把 Markdown 渲染成阅读器可排版的 XHTML，并按标题级别生成章节与目录。
 *
 * 分章规则：
 * - 取「出现至少两次的最小标题级别」作为分章级别；没有重复标题时取文档最小级别；无标题则整篇一章。
 * - 分章标题之前若存在正文，则单独成「前言」章；若只有书名等上级标题，则并入首章。
 * - 自动生成一页简易封面（书名、作者）作为书本首页，并加入目录。
 * - 所有标题注入稳定 id，供目录跳转到章节内位置。
 * - 图片无法随单文件导入，统一渲染为 alt 文本占位。
 *
 * 纯 JVM 实现，不依赖 Android，便于单元测试。
 */
class MarkdownBookRenderer {

    private val parser: Parser = Parser.builder()
        .extensions(EXTENSIONS)
        .build()

    fun render(markdown: String, fallbackTitle: String? = null): MarkdownBook {
        val fallback = fallbackTitle?.trim().orEmpty().ifBlank { "未命名" }
        val normalized = stripBom(markdown).replace("\r\n", "\n").replace('\r', '\n')
        val (frontMatter, body) = splitFrontMatter(normalized)
        // 先把数学公式替换为占位 token，避免 CommonMark 吞掉 LaTeX 反斜杠
        val document = parser.parse(MathSyntax.embedMarkdown(body))

        val topNodes = collectTopLevelNodes(document)
        val headingIds = assignHeadingIds(document)
        val topHeadings = topNodes.filterIsInstance<Heading>()
        val minHeadingLevel = topHeadings.minOfOrNull { it.level }
        val levelCounts = topHeadings.groupingBy { it.level }.eachCount()
        // 出现至少两次的最小级别更接近“章”的粒度；没有重复时退化为最小级别
        val splitLevel = (1..6).firstOrNull { (levelCounts[it] ?: 0) >= 2 } ?: minHeadingLevel

        val title = frontMatter["title"].orEmpty().ifBlank {
            topHeadings.firstOrNull { textOf(it).isNotBlank() }?.let { textOf(it) } ?: fallback
        }
        val author = frontMatter["author"].orEmpty()

        val built = buildChapters(topNodes, splitLevel, title, fallback)

        val renderer = HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .attributeProviderFactory(IdAttributeProviderFactory(headingIds))
            .build()

        val chapters = built.chapters.map { raw ->
            val html = raw.nodes.joinToString("\n") { node -> renderer.render(node) }
            MarkdownChapter(raw.title, wrapHtml(replaceImages(html)))
        }

        val toc = buildToc(
            topNodes = topNodes,
            headingIds = headingIds,
            minLevel = minHeadingLevel ?: 1,
            chapterOfNode = built.chapterOfNode,
            chapterStartNodes = built.chapterStartNodes,
            fallbackTitle = title
        )

        // Markdown 没有封面页，这里生成一张简易首页，并置于正文之前
        val cover = MarkdownChapter(COVER_TITLE, wrapHtml(buildCoverHtml(title, author)))
        val coverToc = MarkdownTocEntry(COVER_TITLE, 0, 0, null)
        val shiftedToc = toc.map { it.copy(chapterIndex = it.chapterIndex + 1) }

        return MarkdownBook(
            title = title,
            author = author,
            chapters = listOf(cover) + chapters,
            toc = listOf(coverToc) + shiftedToc
        )
    }

    // ------------------------------------------------------------- 章节切分

    private class RawChapter(val title: String, val nodes: List<Node>)

    private class ChapterBuild(
        val chapters: List<RawChapter>,
        val chapterOfNode: IntArray,
        val chapterStartNodes: Set<Node>
    )

    private fun buildChapters(
        topNodes: List<Node>,
        splitLevel: Int?,
        docTitle: String,
        fallbackTitle: String
    ): ChapterBuild {
        val chapters = ArrayList<RawChapter>()
        val chapterOfNode = IntArray(topNodes.size)
        val chapterStartNodes = HashSet<Node>()

        val splitIndices = ArrayList<Int>()
        if (splitLevel != null) {
            topNodes.forEachIndexed { index, node ->
                if (node is Heading && node.level == splitLevel && textOf(node).isNotBlank()) {
                    splitIndices.add(index)
                }
            }
        }

        if (splitIndices.isEmpty()) {
            chapters.add(RawChapter(docTitle.ifBlank { fallbackTitle }, topNodes))
            return ChapterBuild(chapters, chapterOfNode, chapterStartNodes)
        }

        val firstSplit = splitIndices[0]
        val preamble = topNodes.subList(0, firstSplit)
        val preambleHasBody = preamble.any { it !is Heading && textOf(it).isNotBlank() }
        val firstSplitHeading = topNodes[firstSplit] as Heading
        val firstSplitTitle = textOf(firstSplitHeading)

        if (preambleHasBody) {
            // 文档以正文开头时，前言章使用书名；书名恰好取自首个分章标题时改用「前言」
            val introTitle = docTitle.ifBlank { fallbackTitle }
                .takeUnless { it == firstSplitTitle }
                ?: "前言"
            chapters.add(RawChapter(introTitle, ArrayList(preamble)))
            for (i in preamble.indices) chapterOfNode[i] = 0
        }

        splitIndices.forEachIndexed { k, from ->
            val to = if (k + 1 < splitIndices.size) splitIndices[k + 1] else topNodes.size
            val nodes = ArrayList<Node>()
            // 章名等上级标题并入首章，避免产生只有标题的空章节
            if (k == 0 && !preambleHasBody) nodes.addAll(preamble)
            nodes.addAll(topNodes.subList(from, to))

            val heading = topNodes[from] as Heading
            val chapterIndex = chapters.size
            chapters.add(
                RawChapter(textOf(heading).ifBlank { "第 ${chapterIndex + 1} 章" }, nodes)
            )
            chapterStartNodes.add(heading)
            for (i in from until to) chapterOfNode[i] = chapterIndex
        }

        if (!preambleHasBody) {
            for (i in preamble.indices) chapterOfNode[i] = 0
        }

        return ChapterBuild(chapters, chapterOfNode, chapterStartNodes)
    }

    // ----------------------------------------------------------------- 目录

    private fun buildToc(
        topNodes: List<Node>,
        headingIds: Map<Node, String>,
        minLevel: Int,
        chapterOfNode: IntArray,
        chapterStartNodes: Set<Node>,
        fallbackTitle: String
    ): List<MarkdownTocEntry> {
        val entries = ArrayList<MarkdownTocEntry>()
        topNodes.forEachIndexed { index, node ->
            if (node !is Heading) return@forEachIndexed
            val title = textOf(node)
            if (title.isBlank()) return@forEachIndexed
            entries.add(
                MarkdownTocEntry(
                    title = title,
                    level = (node.level - minLevel).coerceIn(0, 5),
                    chapterIndex = chapterOfNode.getOrElse(index) { 0 },
                    anchor = if (node in chapterStartNodes) null else headingIds[node]
                )
            )
        }
        if (entries.isEmpty()) {
            entries.add(MarkdownTocEntry(fallbackTitle, 0, 0, null))
        }
        return entries
    }

    // ----------------------------------------------------------------- 工具

    private fun collectTopLevelNodes(document: Node): List<Node> {
        val out = ArrayList<Node>()
        var node = document.firstChild
        while (node != null) {
            out.add(node)
            node = node.next
        }
        return out
    }

    /** 为全部标题分配稳定 id（按文档顺序），用于目录锚点跳转 */
    private fun assignHeadingIds(document: Node): Map<Node, String> {
        val ids = HashMap<Node, String>()
        var counter = 0
        fun walk(parent: Node) {
            var child = parent.firstChild
            while (child != null) {
                if (child is Heading) ids[child] = "h-${counter++}"
                walk(child)
                child = child.next
            }
        }
        walk(document)
        return ids
    }

    private fun textOf(node: Node): String {
        val sb = StringBuilder()
        appendText(node, sb)
        return MathSyntax.plainText(sb.toString()).trim()
    }

    private fun appendText(node: Node, sb: StringBuilder) {
        var child = node.firstChild
        while (child != null) {
            when (child) {
                is Text -> sb.append(child.literal)
                is Code -> sb.append(child.literal)
                is SoftLineBreak, is HardLineBreak -> sb.append(' ')
                else -> appendText(child, sb)
            }
            child = child.next
        }
    }

    private fun wrapHtml(body: String): String =
        "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"></head><body>\n$body\n</body></html>"

    /** 简易书本首页：居中的书名、作者与格式标识 */
    private fun buildCoverHtml(title: String, author: String): String = buildString {
        append("<h1 align=\"center\">").append(escapeHtml(title)).append("</h1>")
        if (author.isNotBlank()) {
            append("<p align=\"center\">").append(escapeHtml(author)).append("</p>")
        }
        append("<hr/>")
        append("<p align=\"center\">Markdown 电子书</p>")
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    /** 图片无法随单文件导入，替换为 alt 文本占位，避免整块内容丢失 */
    private fun replaceImages(html: String): String {
        if (!html.contains("<img", ignoreCase = true)) return html
        return try {
            val doc = Jsoup.parse(html)
            doc.select("img").forEach { img ->
                val alt = img.attr("alt").trim()
                val placeholder = if (alt.isEmpty()) "［图片］" else "［图片：$alt］"
                img.replaceWith(TextNode(placeholder))
            }
            doc.outerHtml()
        } catch (_: Exception) {
            html
        }
    }

    /** 解析 YAML front matter（仅取顶层 key: value），并从正文中剥离 */
    private fun splitFrontMatter(text: String): Pair<Map<String, String>, String> {
        val match = FRONT_MATTER.find(text)
            ?: return emptyMap<String, String>() to text
        val meta = HashMap<String, String>()
        match.groupValues[1].lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) return@forEach
            val key = line.substring(0, idx).trim().lowercase()
            var value = line.substring(idx + 1).trim()
            if (value.length >= 2 &&
                ((value.startsWith("\"") && value.endsWith("\"")) ||
                    (value.startsWith("'") && value.endsWith("'")))
            ) {
                value = value.substring(1, value.length - 1)
            }
            if (key.isNotEmpty() && value.isNotEmpty()) meta[key] = value
        }
        return meta to text.substring(match.range.last + 1)
    }

    private fun stripBom(text: String): String =
        if (text.startsWith('\uFEFF')) text.substring(1) else text

    // ------------------------------------------------------------- HTML 注入

    private class IdAttributeProviderFactory(
        private val ids: Map<Node, String>
    ) : AttributeProviderFactory {
        override fun create(context: AttributeProviderContext): AttributeProvider =
            IdAttributeProvider(ids)
    }

    private class IdAttributeProvider(
        private val ids: Map<Node, String>
    ) : AttributeProvider {
        override fun setAttributes(
            node: Node,
            tagName: String,
            attributes: MutableMap<String, String>
        ) {
            ids[node]?.let { attributes["id"] = it }
        }
    }

    companion object {
        /** 自动生成的首页（封面）章名与目录名 */
        private const val COVER_TITLE = "封面"

        private val EXTENSIONS = listOf(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create()
        )

        /** 首个 --- 块，兼容 CRLF 已归一化为 LF 的文本 */
        private val FRONT_MATTER = Regex("^---[ \\t]*\\n([\\s\\S]*?)\\n---[ \\t]*(?:\\n|$)")

        /** 优先按 UTF-8 解码，非法字节回退 GB18030（兼容旧中文文件） */
        fun decode(bytes: ByteArray): String {
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                try {
                    String(bytes, Charset.forName("GB18030"))
                } catch (_: Exception) {
                    String(bytes, Charsets.UTF_8)
                }
            }
            return if (text.startsWith('\uFEFF')) text.substring(1) else text
        }
    }
}
