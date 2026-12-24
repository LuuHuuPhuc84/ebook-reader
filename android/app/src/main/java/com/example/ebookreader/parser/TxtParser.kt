package com.example.ebookreader.parser

import com.example.ebookreader.model.BookDocument
import com.example.ebookreader.model.BookResource
import com.example.ebookreader.model.TocEntry
import java.io.File
import java.nio.charset.Charset

/**
 * Pure-Kotlin reader for plain-text (.txt) ebooks.
 * Detects UTF-8 BOM, UTF-16LE/BE BOM, UTF-8, and falls back to Windows-1252.
 * Auto-splits long novels into readable chapters and extracts Vietnamese/English chapter TOC.
 */
class TxtDocument(file: File, fallbackTitle: String) : BookDocument {

    override val title: String = fallbackTitle
    override val author: String = "Văn bản TXT"
    override val format: String = "TXT"
    override val coverBytes: ByteArray? = null
    override val coverMimeType: String? = null

    private val chapters = mutableListOf<String>()
    private val plainChapters = mutableListOf<String>()
    private val tocEntries = mutableListOf<TocEntry>()

    override val chapterCount: Int
        get() = chapters.size.coerceAtLeast(1)

    override val toc: List<TocEntry>
        get() = tocEntries

    init {
        val rawBytes = file.readBytes()
        val text = decodeBytes(rawBytes)
        buildChapters(text)
    }

    private fun decodeBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.count { it == '\uFFFD' } <= utf8.length / 100) {
            utf8
        } else {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    private fun buildChapters(rawText: String) {
        val lines = rawText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val chapterHeader = Regex(
            """^\s*(Chương|Chuong|Chapter|Hồi|Hoi|Phần|Phan|Quyển|Quyen)\s+[\dIVXLCDM]+.*$""",
            RegexOption.IGNORE_CASE
        )

        val currentHtml = StringBuilder()
        val currentPlain = StringBuilder()
        var currentTitle = title
        var charCount = 0

        fun flushChapter() {
            val pText = currentPlain.toString().trim()
            if (pText.isEmpty()) return
            val idx = chapters.size
            val wrapped = """<!DOCTYPE html><html><head><meta charset="utf-8"/></head><body>$currentHtml</body></html>"""
            chapters.add(wrapped)
            plainChapters.add(pText)
            tocEntries.add(TocEntry(currentTitle.take(64), idx))
            currentHtml.setLength(0)
            currentPlain.setLength(0)
            charCount = 0
        }

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val isHeading = trimmed.length <= 90 && chapterHeader.matches(trimmed)
            if (isHeading && charCount > 400) {
                flushChapter()
                currentTitle = trimmed
            } else if (charCount >= 65_000) {
                flushChapter()
                currentTitle = "Phần ${chapters.size + 1}"
            }

            if (isHeading) {
                currentTitle = trimmed
                currentHtml.append("<h2>").append(escapeHtml(trimmed)).append("</h2>\n")
            } else {
                currentHtml.append("<p>").append(escapeHtml(trimmed)).append("</p>\n")
            }
            currentPlain.append(trimmed).append('\n')
            charCount += trimmed.length
        }

        flushChapter()

        if (chapters.isEmpty()) {
            val emptyHtml = """<!DOCTYPE html><html><head><meta charset="utf-8"/></head><body><p>File TXT trống.</p></body></html>"""
            chapters.add(emptyHtml)
            plainChapters.add("")
            tocEntries.add(TocEntry(title, 0))
        }
    }

    override fun getChapterPath(index: Int): String = "txt/${index.coerceIn(0, chapters.lastIndex.coerceAtLeast(0))}.html"

    override fun findChapterIndex(path: String): Int {
        val clean = path.trimStart('/').substringBefore('#').substringBefore('?')
        return if (clean.startsWith("txt/")) {
            clean.removePrefix("txt/").removeSuffix(".html").toIntOrNull() ?: -1
        } else -1
    }

    override fun getChapterResource(index: Int): BookResource? {
        if (chapters.isEmpty()) return null
        val safe = index.coerceIn(0, chapters.lastIndex)
        return BookResource(chapters[safe].toByteArray(Charsets.UTF_8), "text/html")
    }

    override fun getResource(path: String): BookResource? {
        val idx = findChapterIndex(path)
        return if (idx >= 0) getChapterResource(idx) else null
    }

    override fun getChapterPlainText(index: Int): String {
        if (plainChapters.isEmpty()) return ""
        return plainChapters[index.coerceIn(0, plainChapters.lastIndex)]
    }

    override fun close() {
        // Already loaded in memory
    }

    private fun escapeHtml(s: String): String {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
