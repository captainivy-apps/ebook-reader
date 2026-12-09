package com.captainivy.ebookreader.data.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.captainivy.ebookreader.data.BookStorage
import com.captainivy.ebookreader.data.epub.ChapterContentParser
import com.captainivy.ebookreader.data.epub.EpubArchive
import com.captainivy.ebookreader.data.epub.EpubParser
import com.captainivy.ebookreader.data.epub.TocEntry
import com.captainivy.ebookreader.data.markdown.MarkdownArchiveWriter
import com.captainivy.ebookreader.data.markdown.MarkdownBookRenderer
import com.captainivy.ebookreader.data.markdown.MarkdownCoverRenderer
import com.captainivy.ebookreader.data.model.Book
import com.captainivy.ebookreader.data.model.Chapter
import com.captainivy.ebookreader.data.model.TocItem
import com.captainivy.ebookreader.data.repo.BookRepository
import com.captainivy.ebookreader.util.Bitmaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 导入电子书：拷贝到内部存储 -> 解析/渲染元数据、目录、字数 -> 生成封面 -> 入库。
 *
 * 支持 EPUB 与 Markdown（.md / .MD）。Markdown 会在导入时先渲染为分章 XHTML，
 * 打包为内部 zip 后交给阅读器统一读取。
 */
class BookImporter(
    private val context: Context,
    private val repository: BookRepository
) {

    private val contentParser = ChapterContentParser()

    suspend fun importUri(uri: Uri): Long = withContext(Dispatchers.IO) {
        val name = resolveDisplayName(uri)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法打开所选文件")
        importStreamInternal(input, name)
    }

    suspend fun importStream(input: InputStream, name: String?): Long = withContext(Dispatchers.IO) {
        importStreamInternal(input, name)
    }

    private fun importStreamInternal(input: InputStream, name: String?): Long {
        val ext = extensionOf(name)
        if (ext != "epub" && ext != "md") {
            throw IllegalArgumentException("仅支持 EPUB 与 Markdown（.md）文件")
        }
        val storage = repository.storage()
        val source = storage.newBookFile(ext)
        try {
            input.use { from ->
                source.outputStream().use { to -> from.copyTo(to) }
            }
            return when (ext) {
                "md" -> importMarkdownBook(source, name)
                else -> importEpubFile(source, name)
            }
        } catch (e: Exception) {
            storage.deleteQuietly(source)
            throw e
        }
    }

    // ------------------------------------------------------------------ EPUB

    /** 阻塞式解析并入库，调用方需在 IO 线程 */
    private fun importEpubFile(file: File, fallbackTitle: String? = null): Long {
        val archive = EpubArchive.open(file)
        val data = try {
            EpubParser().parse(archive)
        } catch (e: Exception) {
            archive.close()
            throw IllegalArgumentException("解析 EPUB 失败：${e.message}")
        }

        val coverPath = try {
            extractCover(archive, data.metadata.coverHref)
        } catch (_: Exception) {
            null
        }
        archive.close()

        var start = 0
        val chapters = data.spine.map { sc ->
            val chapter = Chapter(
                bookId = 0,
                idx = sc.index,
                title = sc.title,
                href = sc.href,
                charStart = start,
                charCount = sc.charCount
            )
            start += sc.charCount
            chapter
        }
        val toc = flattenToc(data.toc)

        val book = Book(
            title = data.metadata.title.ifBlank {
                fallbackTitle?.substringBeforeLast('.')?.ifBlank { null } ?: file.nameWithoutExtension
            },
            author = data.metadata.author,
            filePath = file.absolutePath,
            coverPath = coverPath,
            format = "epub",
            fileSize = file.length(),
            addedAt = System.currentTimeMillis(),
            lastReadAt = null,
            chapterCount = data.spine.size,
            totalChars = data.totalChars,
            currentChapter = 0,
            currentOffset = 0,
            finished = false
        )
        return repository.insert(book, chapters, toc)
    }

    private fun extractCover(archive: EpubArchive, coverHref: String?): String? {
        if (coverHref.isNullOrBlank()) return null
        val bytes = archive.readBytes(coverHref) ?: return null
        val bitmap = Bitmaps.decodeSampled(bytes, 400, 600) ?: return null
        val file = repository.storage().newCoverFile()
        val saved = try {
            Bitmaps.savePng(bitmap, file)
        } finally {
            // 及时回收，避免批量导入时位图堆积占用内存
            bitmap.recycle()
        }
        return if (saved) file.absolutePath else null
    }

    private fun flattenToc(entries: List<TocEntry>): List<TocItem> {
        val out = ArrayList<TocItem>()
        var order = 0
        fun walk(list: List<TocEntry>) {
            for (e in list) {
                out.add(
                    TocItem(
                        bookId = 0,
                        order = order++,
                        title = e.title,
                        level = e.level,
                        spineIndex = e.spineIndex.coerceAtLeast(0),
                        anchor = e.anchor
                    )
                )
                walk(e.children)
            }
        }
        walk(entries)
        return out
    }

    // -------------------------------------------------------------- Markdown

    /**
     * 先渲染再入库：Markdown -> 分章 XHTML（按标题级别生成目录） -> 内部 zip。
     * 原始 Markdown 保留在 zip 的 source.md 中，临时文件导入成功后删除。
     */
    private fun importMarkdownBook(source: File, displayName: String?): Long {
        val storage = repository.storage()
        val bytes = try {
            source.readBytes()
        } catch (e: Exception) {
            throw IllegalArgumentException("读取 Markdown 失败：${e.message}")
        }
        val markdown = MarkdownBookRenderer.decode(bytes)
        val fallbackTitle = displayName?.substringBeforeLast('.')?.trim()?.ifBlank { null }
        val rendered = MarkdownBookRenderer().render(markdown, fallbackTitle)
        val bookTitle = rendered.title.ifBlank { fallbackTitle ?: source.nameWithoutExtension }

        val archive = storage.newBookFile("md.zip")
        var coverFile: File? = null
        try {
            MarkdownArchiveWriter.write(rendered, bytes, archive)
            coverFile = createCover(storage, bookTitle, rendered.author)

            var start = 0
            val chapters = rendered.chapters.mapIndexed { index, chapter ->
                val count = contentParser.countChars(chapter.xhtml)
                Chapter(
                    bookId = 0,
                    idx = index,
                    title = chapter.title,
                    href = MarkdownArchiveWriter.chapterEntry(index),
                    charStart = start,
                    charCount = count
                ).also { start += count }
            }
            val lastChapter = chapters.lastIndex.coerceAtLeast(0)
            val toc = rendered.toc.mapIndexed { order, entry ->
                TocItem(
                    bookId = 0,
                    order = order,
                    title = entry.title,
                    level = entry.level,
                    spineIndex = entry.chapterIndex.coerceIn(0, lastChapter),
                    anchor = entry.anchor
                )
            }

            val book = Book(
                title = bookTitle,
                author = rendered.author.ifBlank { "未知作者" },
                filePath = archive.absolutePath,
                coverPath = coverFile?.absolutePath,
                format = "md",
                fileSize = archive.length(),
                addedAt = System.currentTimeMillis(),
                lastReadAt = null,
                chapterCount = chapters.size,
                totalChars = start,
                currentChapter = 0,
                currentOffset = 0,
                finished = false
            )
            val id = repository.insert(book, chapters, toc)
            storage.deleteQuietly(source)
            return id
        } catch (e: Exception) {
            storage.deleteQuietly(archive)
            storage.deleteQuietly(coverFile)
            throw e
        }
    }

    /** 生成 Markdown 简易封面图；失败时不影响导入 */
    private fun createCover(
        storage: BookStorage,
        title: String,
        author: String
    ): File? = try {
        val bitmap = MarkdownCoverRenderer.render(title, author)
        val file = storage.newCoverFile()
        val saved = try {
            Bitmaps.savePng(bitmap, file)
        } finally {
            bitmap.recycle()
        }
        if (saved) {
            file
        } else {
            storage.deleteQuietly(file)
            null
        }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------ utils

    /** 从 SAF Uri 读取文件名，用于判断格式与兜底书名 */
    private fun resolveDisplayName(uri: Uri): String? {
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }?.let { if (it.isNotBlank()) return it }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun extensionOf(name: String?): String {
        if (name.isNullOrBlank()) return "epub"
        return name.substringAfterLast('.', "").trim().lowercase()
    }
}
