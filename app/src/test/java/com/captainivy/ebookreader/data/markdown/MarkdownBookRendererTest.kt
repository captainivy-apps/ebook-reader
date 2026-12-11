package com.captainivy.ebookreader.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile
import com.captainivy.ebookreader.data.math.MathSyntax

class MarkdownBookRendererTest {

    private val renderer = MarkdownBookRenderer()

    @Test
    fun `splits at repeated top heading level and builds hierarchical toc`() {
        val md = """
            # 第一章
            正文一

            ## 小节 A
            内容 A

            # 第二章
            正文二

            ## 小节 B
            内容 B
        """.trimIndent()

        val book = renderer.render(md, "book")

        assertEquals("第一章", book.title)
        assertEquals(3, book.chapters.size)
        assertEquals(listOf("封面", "第一章", "第二章"), book.chapters.map { it.title })

        assertEquals(listOf(0, 0, 1, 0, 1), book.toc.map { it.level })
        assertEquals(listOf(0, 1, 1, 2, 2), book.toc.map { it.chapterIndex })
        assertNull(book.toc[1].anchor)
        assertNull(book.toc[3].anchor)
        assertNotNull(book.toc[2].anchor)
        assertNotNull(book.toc[4].anchor)
        assertNotEquals(book.toc[2].anchor, book.toc[4].anchor)
        assertTrue(book.chapters[1].xhtml.contains("id=\"h-1\""))
    }

    @Test
    fun `single document title splits at subsections and merges title into first chapter`() {
        val md = """
            # 书名

            ## 第一章
            内容一

            ## 第二章
            内容二
        """.trimIndent()

        val book = renderer.render(md, "fallback")

        assertEquals("书名", book.title)
        assertEquals(3, book.chapters.size)
        assertEquals(listOf("封面", "第一章", "第二章"), book.chapters.map { it.title })
        assertTrue(book.chapters[1].xhtml.contains("书名"))
        assertEquals(listOf(0, 0, 1, 1), book.toc.map { it.level })
        assertEquals(listOf(0, 1, 1, 2), book.toc.map { it.chapterIndex })
        assertNull(book.toc[2].anchor)
        assertNull(book.toc[3].anchor)
    }

    @Test
    fun `preamble body becomes a preface chapter`() {
        val md = """
            前言内容

            ## 第一章
            内容一

            ## 第二章
            内容二
        """.trimIndent()

        val book = renderer.render(md, "书名")

        assertEquals(4, book.chapters.size)
        assertEquals(listOf("封面", "前言", "第一章", "第二章"), book.chapters.map { it.title })
        assertEquals(listOf(0, 2, 3), book.toc.map { it.chapterIndex })
    }

    @Test
    fun `document without headings becomes a single chapter`() {
        val book = renderer.render("正文内容\n\n更多内容", "我的文档")

        assertEquals("我的文档", book.title)
        assertEquals(2, book.chapters.size)
        assertEquals(listOf("封面", "我的文档"), book.chapters.map { it.title })
        assertEquals(2, book.toc.size)
        assertEquals(listOf("封面", "我的文档"), book.toc.map { it.title })
        assertEquals(listOf(0, 1), book.toc.map { it.chapterIndex })
        assertNull(book.toc[0].anchor)
        assertNull(book.toc[1].anchor)
    }

    @Test
    fun `front matter provides title and author and is stripped from content`() {
        val md = """
            ---
            title: "我的书"
            author: 张三
            ---
            # 第一章
            内容
        """.trimIndent()

        val book = renderer.render(md, "fallback")

        assertEquals("我的书", book.title)
        assertEquals("张三", book.author)
        assertTrue(book.chapters[0].xhtml.contains("我的书"))
        assertTrue(book.chapters[0].xhtml.contains("张三"))
        assertFalse(book.chapters[1].xhtml.contains("author:"))
        assertFalse(book.chapters[1].xhtml.contains("---"))
    }

    @Test
    fun `generates a simple cover page as first chapter and toc entry`() {
        val book = renderer.render("# 第一章\n内容", "book")

        assertEquals("封面", book.chapters[0].title)
        assertTrue(book.chapters[0].xhtml.contains("第一章"))
        assertTrue(book.chapters[0].xhtml.contains("Markdown 电子书"))
        assertEquals("封面", book.toc[0].title)
        assertEquals(0, book.toc[0].chapterIndex)
        assertNull(book.toc[0].anchor)
    }

    @Test
    fun `images are replaced by alt text placeholders`() {
        val md = """
            # 第一章
            ![示意图](images/a.png)
        """.trimIndent()

        val book = renderer.render(md, "book")

        assertTrue(book.chapters[1].xhtml.contains("［图片：示意图］"))
        assertFalse(book.chapters[1].xhtml.contains("<img"))
    }

    @Test
    fun `tables keep html structure for parser to render with borders`() {
        val md = """
            # 第一章

            | 名称 | 数量 |
            | --- | --- |
            | 苹果 | 3 |
        """.trimIndent()

        val book = renderer.render(md, "book")
        val html = book.chapters[1].xhtml

        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("<th>名称</th>"))
        assertTrue(html.contains("<td>苹果</td>"))
    }

    @Test
    fun `math formulas survive markdown rendering as tokens`() {
        val md = """
            # 公式 ${'$'}x^2${'$'}
            行内公式 ${'$'}E=mc^2${'$'}

            ${'$'}${'$'}
            \frac{1}{2}
            ${'$'}${'$'}
        """.trimIndent()

        val book = renderer.render(md, "book")
        val html = book.chapters[1].xhtml

        assertEquals("公式 x^2", book.title)
        assertEquals(3, MathSyntax.formulasIn(html).size)
        assertTrue(MathSyntax.plainText(html).contains("E=mc^2"))
        assertTrue(MathSyntax.plainText(html).contains("\\frac{1}{2}"))
    }

    @Test
    fun `archive writer stores chapter entries and original source`() {
        val md = "# 第一章\n正文\n\n# 第二章\n正文"
        val book = renderer.render(md, "book")
        val file = File.createTempFile("mdbook", ".zip")
        try {
            MarkdownArchiveWriter.write(book, md.toByteArray(Charsets.UTF_8), file)

            ZipFile(file).use { zip ->
                assertNotNull(zip.getEntry("source.md"))
                book.chapters.indices.forEach { index ->
                    val entry = zip.getEntry(MarkdownArchiveWriter.chapterEntry(index))
                    assertNotNull(entry)
                    assertTrue(entry.size > 0)
                }
                assertNull(zip.getEntry(MarkdownArchiveWriter.chapterEntry(book.chapters.size)))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `decode falls back to gb18030 for legacy files`() {
        val bytes = "中文内容".toByteArray(Charset.forName("GB18030"))

        assertEquals("中文内容", MarkdownBookRenderer.decode(bytes))
    }

    @Test
    fun `decode strips utf8 bom`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "# 标题".toByteArray(Charsets.UTF_8)

        assertEquals("# 标题", MarkdownBookRenderer.decode(bytes))
    }
}
