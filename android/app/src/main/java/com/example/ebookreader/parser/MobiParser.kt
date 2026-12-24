package com.example.ebookreader.parser

import com.example.ebookreader.model.BookDocument
import com.example.ebookreader.model.BookResource
import com.example.ebookreader.model.TocEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure-Kotlin reader for PalmDB-based .mobi and .prc (MOBI6 / PalmDOC) ebooks.
 * Supports:
 *  - Uncompressed (type 1) & PalmDOC LZ77 (type 2) decompression
 *  - UTF-8 (65001) & Windows-1252 (1252) encodings
 *  - Trailing bytes stripping (extraDataFlags + multibyte UTF-8 overlap)
 *  - EXTH metadata (title, author, cover offset)
 *  - Embedded image extraction & recindex/kindle:embed URL rewriting
 *  - Automatic chapter splitting on <mbp:pagebreak> or large paragraph boundaries
 */
class MobiDocument(file: File, fallbackTitle: String, override val format: String) : BookDocument {

    override var title: String = fallbackTitle
        private set
    override var author: String = "Không rõ tác giả"
        private set
    override var coverBytes: ByteArray? = null
        private set
    override var coverMimeType: String? = null
        private set

    private val chapters = mutableListOf<String>()
    private val chapterPlainTexts = mutableListOf<String>()
    private val tocEntries = mutableListOf<TocEntry>()
    private val images = HashMap<Int, BookResource>() // 1-based image index -> image resource

    override val chapterCount: Int
        get() = chapters.size.coerceAtLeast(1)

    override val toc: List<TocEntry>
        get() = tocEntries

    init {
        parse(file)
    }

    private fun parse(file: File) {
        val data = RandomAccessFile(file, "r").use { raf ->
            val len = raf.length().toInt()
            val buf = ByteArray(len)
            raf.readFully(buf)
            buf
        }

        if (data.size < 78) {
            setErrorChapter("File không đúng định dạng MOBI/PRC (kích thước quá nhỏ).")
            return
        }

        // PalmDB Header
        val dbName = readCString(data, 0, 32).replace('_', ' ').trim()
        if (dbName.isNotBlank()) title = dbName

        val numRecords = u16(data, 76)
        if (numRecords <= 0 || 78 + numRecords * 8 > data.size) {
            setErrorChapter("Cấu trúc bản ghi PalmDB không hợp lệ.")
            return
        }

        val recordOffsets = IntArray(numRecords)
        for (i in 0 until numRecords) {
            recordOffsets[i] = u32(data, 78 + i * 8).toInt()
        }

        fun recordSlice(index: Int): ByteArray {
            val start = recordOffsets[index].coerceIn(0, data.size)
            val end = if (index + 1 < numRecords) recordOffsets[index + 1].coerceIn(start, data.size) else data.size
            return data.copyOfRange(start, end)
        }

        // Record 0: PalmDOC Header (16 bytes) + optional MOBI Header + EXTH Header
        val rec0 = recordSlice(0)
        if (rec0.size < 16) {
            setErrorChapter("Header bản ghi 0 của file MOBI/PRC bị thiếu.")
            return
        }

        val compression = u16(rec0, 0)
        val textLength = u32(rec0, 4).toInt()
        val textRecordCount = u16(rec0, 8).coerceAtMost(numRecords - 1)
        val encryptionType = u16(rec0, 12)

        if (encryptionType != 0) {
            setErrorChapter("File này đang bị khóa DRM (encryption=$encryptionType) nên không thể đọc trực tiếp.")
            return
        }

        if (compression != 1 && compression != 2) {
            setErrorChapter(
                if (compression == 17480) {
                    "File này dùng nén HUFF/CDIC cũ chưa được hỗ trợ. Bạn có thể chuyển sang EPUB bằng Calibre để đọc mượt nhất."
                } else {
                    "Kiểu nén PalmDB ($compression) chưa được hỗ trợ."
                }
            )
            return
        }

        val hasMobiHeader = rec0.size >= 36 &&
            rec0[16] == 'M'.code.toByte() &&
            rec0[17] == 'O'.code.toByte() &&
            rec0[18] == 'B'.code.toByte() &&
            rec0[19] == 'I'.code.toByte()

        var charset: Charset = Charsets.UTF_8
        var firstImageIndex = -1
        var extraDataFlags = 0
        var coverOffset = -1
        var isHtml = false

        if (hasMobiHeader) {
            val mobiHeaderLen = u32(rec0, 20).toInt()
            val textEncoding = if (rec0.size >= 32) u32(rec0, 28).toInt() else 65001
            charset = when (textEncoding) {
                65001 -> Charsets.UTF_8
                1252 -> Charset.forName("windows-1252")
                else -> Charsets.UTF_8
            }

            if (rec0.size >= 92) {
                val fullNameOffset = u32(rec0, 84).toInt()
                val fullNameLength = u32(rec0, 88).toInt()
                if (fullNameOffset in 0 until rec0.size && fullNameLength > 0 && fullNameOffset + fullNameLength <= rec0.size) {
                    val fullName = String(rec0, fullNameOffset, fullNameLength, charset).trim()
                    if (fullName.isNotBlank()) title = fullName
                }
            }

            if (rec0.size >= 112) {
                firstImageIndex = u32(rec0, 108).toInt()
            }

            if (mobiHeaderLen >= 228 && rec0.size >= 244) {
                extraDataFlags = u16(rec0, 242)
            } else if (mobiHeaderLen >= 226 && rec0.size >= 242) {
                extraDataFlags = u16(rec0, 240)
            }

            // EXTH header
            val exthFlags = if (rec0.size >= 132) u32(rec0, 128).toInt() else 0
            val exthOffset = 16 + mobiHeaderLen
            if ((exthFlags and 0x40) != 0 && exthOffset + 12 <= rec0.size &&
                rec0[exthOffset] == 'E'.code.toByte() &&
                rec0[exthOffset + 1] == 'X'.code.toByte() &&
                rec0[exthOffset + 2] == 'T'.code.toByte() &&
                rec0[exthOffset + 3] == 'H'.code.toByte()
            ) {
                val exthCount = u32(rec0, exthOffset + 8).toInt()
                var pos = exthOffset + 12
                val authors = mutableListOf<String>()
                var exthTitle: String? = null
                for (i in 0 until exthCount) {
                    if (pos + 8 > rec0.size) break
                    val recType = u32(rec0, pos).toInt()
                    val recLen = u32(rec0, pos + 4).toInt()
                    if (recLen < 8 || pos + recLen > rec0.size) break
                    val valBytes = rec0.copyOfRange(pos + 8, pos + recLen)
                    when (recType) {
                        100 -> {
                            val a = String(valBytes, charset).trim()
                            if (a.isNotBlank()) authors.add(a)
                        }
                        503 -> {
                            val t = String(valBytes, charset).trim()
                            if (t.isNotBlank()) exthTitle = t
                        }
                        201 -> if (valBytes.size >= 4) coverOffset = u32(valBytes, 0).toInt()
                    }
                    pos += recLen
                }
                if (!exthTitle.isNullOrBlank()) title = exthTitle
                if (authors.isNotEmpty()) author = authors.joinToString(", ")
            }
        } else {
            // Plain PalmDOC (.prc TEXtREAd) often uses Windows-1252 or UTF-8
            charset = Charsets.UTF_8
        }

        // Decompress text records
        val textOut = ByteArrayOutputStream(textLength.coerceAtLeast(1024).coerceAtMost(20 * 1024 * 1024))
        for (i in 1..textRecordCount) {
            var rec = recordSlice(i)
            val trail = trailingBytesSize(rec, extraDataFlags)
            if (trail > 0 && trail < rec.size) {
                rec = rec.copyOfRange(0, rec.size - trail)
            }
            val decompressed = if (compression == 2) decompressPalmDoc(rec) else rec
            textOut.write(decompressed)
        }

        val rawTextBytes = textOut.toByteArray()
        val decodedText = decodeSmart(rawTextBytes, charset)

        // Extract images
        if (firstImageIndex in 1 until numRecords) {
            var imgNum = 1
            for (i in firstImageIndex until numRecords) {
                val imgRec = recordSlice(i)
                val mime = detectImageMime(imgRec) ?: break
                images[imgNum] = BookResource(imgRec, mime)
                if (coverOffset >= 0 && (i - firstImageIndex) == coverOffset) {
                    coverBytes = imgRec
                    coverMimeType = mime
                }
                imgNum++
            }
            if (coverBytes == null && images.containsKey(1)) {
                coverBytes = images[1]?.bytes
                coverMimeType = images[1]?.mimeType
            }
        }

        // Detect if content is HTML or plain text
        val sample = decodedText.take(2000).lowercase(Locale.ROOT)
        isHtml = sample.contains("<html") || sample.contains("<body") || sample.contains("<p") ||
            sample.contains("<div") || sample.contains("<br") || sample.contains("<mbp:pagebreak")

        val bodyHtml = if (isHtml) {
            prepareMobiHtml(decodedText)
        } else {
            plainTextToHtml(decodedText)
        }

        splitIntoChapters(bodyHtml)
    }

    private fun prepareMobiHtml(raw: String): String {
        var html = raw
            // Remove stray null bytes
            .replace("\u0000", "")
            // Rewrite recindex="00001" or recindex=1 to virtual URL
            .replace(Regex("""(?i)recindex\s*=\s*["']?(\d+)["']?""")) { m ->
                val idx = m.groupValues[1].toIntOrNull() ?: 1
                """src="https://book.local/img/$idx""""
            }
            // Rewrite kindle:embed:0001 style image references
            .replace(Regex("""(?i)src\s*=\s*["']kindle:embed:([0-9a-fA-F]+)[^"']*["']""")) { m ->
                val idx = m.groupValues[1].toIntOrNull(16) ?: 1
                """src="https://book.local/img/$idx""""
            }
            // Remove legacy font/body bgcolor overrides so reader themes work cleanly
            .replace(Regex("""(?i)<body[^>]*>"""), "<body>")
            .replace(Regex("""(?i)\b(bgcolor|color)\s*=\s*["'][^"']*["']"""), "")
            .replace(Regex("""(?i)style\s*=\s*["'][^"']*color\s*:[^"']*["']"""), "")

        // Extract body content if present
        val bodyMatcher = Pattern.compile("(?is)<body[^>]*>(.*?)</body>").matcher(html)
        if (bodyMatcher.find()) {
            html = bodyMatcher.group(1) ?: html
        }
        return html
    }

    private fun plainTextToHtml(text: String): String {
        val sb = StringBuilder()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                sb.append("<br/>")
            } else {
                sb.append("<p>").append(escapeHtml(trimmed)).append("</p>\n")
            }
        }
        return sb.toString()
    }

    private fun splitIntoChapters(fullHtml: String) {
        val pageBreakRegex = Regex("""(?i)<mbp:pagebreak\s*/?>""")
        val rawParts = fullHtml.split(pageBreakRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val finalParts = mutableListOf<String>()
        val maxChunkChars = 90_000

        for (part in rawParts) {
            if (part.length <= maxChunkChars) {
                finalParts.add(part)
            } else {
                // Split very large sections on </p> boundaries so WebView stays fast
                var start = 0
                while (start < part.length) {
                    if (start + maxChunkChars >= part.length) {
                        finalParts.add(part.substring(start))
                        break
                    }
                    var splitAt = part.indexOf("</p>", start + maxChunkChars)
                    if (splitAt < 0 || splitAt - start > maxChunkChars + 20_000) {
                        splitAt = part.indexOf("<br", start + maxChunkChars)
                    }
                    if (splitAt < 0) {
                        finalParts.add(part.substring(start))
                        break
                    }
                    val endIdx = if (part.startsWith("</p>", splitAt)) splitAt + 4 else splitAt
                    finalParts.add(part.substring(start, endIdx))
                    start = endIdx
                }
            }
        }

        if (finalParts.isEmpty()) {
            setErrorChapter("Không tìm thấy nội dung văn bản trong file này.")
            return
        }

        val headingRegex = Regex("""(?is)<h[1-3][^>]*>(.*?)</h[1-3]>""")
        finalParts.forEachIndexed { idx, part ->
            var tocAnchorCount = 0
            val partWithAnchors = headingRegex.replace(part) { m ->
                val anchorId = "toc_${idx}_${tocAnchorCount++}"
                val rawHeading = EpubDocument.stripHtml(m.groupValues[1]).replace(Regex("\\s+"), " ").trim().take(64)
                if (rawHeading.isNotBlank()) {
                    tocEntries.add(TocEntry(rawHeading, idx, anchorId, 0))
                }
                """<a id="$anchorId"></a>${m.value}"""
            }
            val wrapped = """<!DOCTYPE html><html><head><meta charset="utf-8"/></head><body>$partWithAnchors</body></html>"""
            chapters.add(wrapped)
            chapterPlainTexts.add(EpubDocument.stripHtml(part))

            if (tocAnchorCount == 0) {
                val label = if (finalParts.size == 1) title else "Phần ${idx + 1}"
                tocEntries.add(TocEntry(label, idx))
            }
        }
    }

    private fun setErrorChapter(message: String) {
        val html = """<!DOCTYPE html><html><head><meta charset="utf-8"/></head><body><h3>Không mở được nội dung</h3><p>${escapeHtml(message)}</p></body></html>"""
        chapters.clear()
        chapterPlainTexts.clear()
        tocEntries.clear()
        chapters.add(html)
        chapterPlainTexts.add(message)
        tocEntries.add(TocEntry("Thông báo", 0))
    }

    override fun getChapterPath(index: Int): String = "chapter/${index.coerceIn(0, chapters.lastIndex.coerceAtLeast(0))}.html"

    override fun findChapterIndex(path: String): Int {
        val clean = path.trimStart('/').substringBefore('#').substringBefore('?')
        if (clean.startsWith("chapter/")) {
            return clean.removePrefix("chapter/").removeSuffix(".html").toIntOrNull() ?: -1
        }
        return -1
    }

    override fun getChapterResource(index: Int): BookResource? {
        if (chapters.isEmpty()) return null
        val safe = index.coerceIn(0, chapters.lastIndex)
        return BookResource(chapters[safe].toByteArray(Charsets.UTF_8), "text/html")
    }

    override fun getResource(path: String): BookResource? {
        val clean = path.trimStart('/')
        if (clean.startsWith("chapter/")) {
            val idx = clean.removePrefix("chapter/").removeSuffix(".html").toIntOrNull() ?: return null
            return getChapterResource(idx)
        }
        if (clean.startsWith("img/")) {
            val idx = clean.removePrefix("img/").toIntOrNull() ?: return null
            return images[idx]
        }
        return null
    }

    override fun getChapterPlainText(index: Int): String {
        if (chapterPlainTexts.isEmpty()) return ""
        return chapterPlainTexts[index.coerceIn(0, chapterPlainTexts.lastIndex)]
    }

    override fun close() {
        // Nothing to close; data already parsed in memory
    }

    companion object {
        private fun u16(buf: ByteArray, offset: Int): Int {
            return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
        }

        private fun u32(buf: ByteArray, offset: Int): Long {
            return ((buf[offset].toLong() and 0xFF) shl 24) or
                ((buf[offset + 1].toLong() and 0xFF) shl 16) or
                ((buf[offset + 2].toLong() and 0xFF) shl 8) or
                (buf[offset + 3].toLong() and 0xFF)
        }

        private fun readCString(buf: ByteArray, offset: Int, maxLen: Int): String {
            var end = offset
            val limit = (offset + maxLen).coerceAtMost(buf.size)
            while (end < limit && buf[end] != 0.toByte()) end++
            return String(buf, offset, end - offset, Charsets.UTF_8)
        }

        /** Standard PalmDOC LZ77 decompression. */
        private fun decompressPalmDoc(src: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(src.size * 2)
            var i = 0
            while (i < src.size) {
                val c = src[i++].toInt() and 0xFF
                when {
                    c == 0 -> out.write(0)
                    c in 1..8 -> {
                        val count = c.coerceAtMost(src.size - i)
                        if (count > 0) {
                            out.write(src, i, count)
                            i += count
                        }
                    }
                    c in 9..0x7F -> out.write(c)
                    c in 0x80..0xBF -> {
                        if (i >= src.size) break
                        val next = src[i++].toInt() and 0xFF
                        val pair = (c shl 8) or next
                        val dist = (pair shr 3) and 0x07FF
                        val len = (pair and 0x07) + 3
                        if (dist > 0) {
                            val current = out.toByteArray()
                            val startPos = current.size - dist
                            for (j in 0 until len) {
                                val idx = startPos + j
                                if (idx in current.indices) {
                                    out.write(current[idx].toInt())
                                } else if (idx >= current.size) {
                                    // Overlapping copy
                                    val arr = out.toByteArray()
                                    if (idx in arr.indices) out.write(arr[idx].toInt())
                                }
                            }
                        }
                    }
                    else -> {
                        // 0xC0..0xFF: space + (c xor 0x80)
                        out.write(' '.code)
                        out.write(c xor 0x80)
                    }
                }
            }
            return out.toByteArray()
        }

        /** Strip MOBI trailing entry data according to extraDataFlags. */
        private fun trailingBytesSize(rec: ByteArray, flags: Int): Int {
            if (flags == 0 || rec.isEmpty()) return 0
            var size = 0
            var bit = 1
            while (bit < 16) {
                if ((flags and (1 shl bit)) != 0) {
                    size += readBackwardVarInt(rec, rec.size - size)
                }
                bit++
            }
            if ((flags and 1) != 0) {
                val pos = rec.size - size - 1
                if (pos >= 0) {
                    size += (rec[pos].toInt() and 0x03) + 1
                }
            }
            return size.coerceIn(0, rec.size)
        }

        private fun readBackwardVarInt(data: ByteArray, endExclusive: Int): Int {
            var value = 0
            var shift = 0
            var i = endExclusive - 1
            var count = 0
            while (i >= 0 && count < 4) {
                val b = data[i].toInt() and 0xFF
                value = value or ((b and 0x7F) shl shift)
                shift += 7
                i--
                count++
                if ((b and 0x80) != 0) break
            }
            return value
        }

        private fun detectImageMime(bytes: ByteArray): String? {
            if (bytes.size < 4) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            return when {
                b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF -> "image/jpeg"
                b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 -> "image/png"
                b0 == 0x47 && b1 == 0x49 && b2 == 0x46 -> "image/gif"
                else -> null
            }
        }

        private fun decodeSmart(bytes: ByteArray, preferred: Charset): String {
            if (preferred == Charsets.UTF_8) {
                return String(bytes, Charsets.UTF_8)
            }
            // If bytes actually look like valid UTF-8 with Vietnamese chars, prefer UTF-8
            val utf8 = String(bytes, Charsets.UTF_8)
            val replacementCount = utf8.count { it == '\uFFFD' }
            return if (replacementCount == 0) utf8 else String(bytes, preferred)
        }

        private fun escapeHtml(s: String): String {
            return s
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
        }
    }
}
