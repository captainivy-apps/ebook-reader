package com.captainivy.ebookreader.data.markdown

import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把渲染后的 Markdown 分章写入内部 zip。
 *
 * 阅读器统一通过 [com.captainivy.ebookreader.data.epub.EpubArchive] 按路径读取章节内容，
 * 因此这里只需生成 `chapter-N.xhtml` 条目；同时保留原始 Markdown（`source.md`），
 * 便于日后重新渲染。
 */
object MarkdownArchiveWriter {

    fun write(book: MarkdownBook, source: ByteArray?, dest: File) {
        dest.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            if (source != null && source.isNotEmpty()) {
                zip.putNextEntry(ZipEntry(SOURCE_ENTRY))
                zip.write(source)
                zip.closeEntry()
            }
            book.chapters.forEachIndexed { index, chapter ->
                zip.putNextEntry(ZipEntry(chapterEntry(index)))
                zip.write(chapter.xhtml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    fun chapterEntry(index: Int): String = "chapter-$index.xhtml"

    const val SOURCE_ENTRY = "source.md"
}
