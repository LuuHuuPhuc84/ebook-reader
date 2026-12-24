package com.example.ebookreader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.ebookreader.model.BookItem
import com.example.ebookreader.model.BookmarkItem
import com.example.ebookreader.parser.BookOpener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

class BookRepository(private val context: Context) {
    private val baseDir: File get() = AccountStore.profileDir(context)
    private val booksDir: File get() = File(baseDir, "books").apply { mkdirs() }
    private val coversDir: File get() = File(baseDir, "covers").apply { mkdirs() }
    private val libraryFile: File get() = File(baseDir, "library.json")

    fun loadBooks(): MutableList<BookItem> {
        if (!libraryFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(libraryFile.readText(Charsets.UTF_8))
            val list = mutableListOf<BookItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val filePath = o.optString("filePath")
                if (filePath.isNotBlank() && File(filePath).exists()) {
                    list.add(
                        BookItem(
                            id = o.getString("id"),
                            title = o.optString("title", "Không tiêu đề"),
                            author = o.optString("author", "Không rõ tác giả"),
                            format = o.optString("format", "EPUB"),
                            filePath = filePath,
                            coverPath = o.optString("coverPath").takeIf { it.isNotBlank() && File(it).exists() },
                            fileSize = o.optLong("fileSize", 0L),
                            chapterCount = o.optInt("chapterCount", 1).coerceAtLeast(1),
                            currentChapter = o.optInt("currentChapter", 0).coerceAtLeast(0),
                            scrollFraction = o.optDouble("scrollFraction", 0.0).toFloat().coerceIn(0f, 1f),
                            overallProgress = o.optInt("overallProgress", 0).coerceIn(0, 100),
                            isFinished = o.optBoolean("isFinished", false),
                            shelfName = o.optString("shelfName", ""),
                            totalReadingSeconds = o.optLong("totalReadingSeconds", 0L),
                            lastSnippet = o.optString("lastSnippet", ""),
                            addedAt = o.optLong("addedAt", System.currentTimeMillis()),
                            lastReadAt = o.optLong("lastReadAt", 0L)
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveBooks(books: List<BookItem>) {
        val arr = JSONArray()
        for (b in books) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("title", b.title)
            o.put("author", b.author)
            o.put("format", b.format)
            o.put("filePath", b.filePath)
            o.put("coverPath", b.coverPath ?: "")
            o.put("fileSize", b.fileSize)
            o.put("chapterCount", b.chapterCount)
            o.put("currentChapter", b.currentChapter)
            o.put("scrollFraction", b.scrollFraction.toDouble())
            o.put("overallProgress", b.overallProgress)
            o.put("isFinished", b.isFinished)
            o.put("shelfName", b.shelfName)
            o.put("totalReadingSeconds", b.totalReadingSeconds)
            o.put("lastSnippet", b.lastSnippet)
            o.put("addedAt", b.addedAt)
            o.put("lastReadAt", b.lastReadAt)
            arr.put(o)
        }
        writeAtomic(libraryFile, arr.toString())
    }

    fun importBook(uri: Uri): Result<BookItem> {
        return try {
            val displayName = resolveDisplayName(uri) ?: "book_${System.currentTimeMillis()}.epub"
            val extRaw = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val format = when (extRaw) {
                "epub" -> "EPUB"
                "mobi" -> "MOBI"
                "prc" -> "PRC"
                "pdf" -> "PDF"
                "txt" -> "TXT"
                else -> detectFormatFromUri(uri)
                    ?: return Result.failure(IllegalArgumentException("Chỉ hỗ trợ file .epub, .mobi, .prc, .pdf, .txt"))
            }

            val id = UUID.randomUUID().toString()
            val ext = format.lowercase(Locale.ROOT)
            val destFile = File(booksDir, "$id.$ext")

            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return Result.failure(IllegalStateException("Không thể đọc file đã chọn."))

            val fallbackTitle = displayName.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Sách mới" }
            var coverPath: String? = null
            val title: String
            val author: String
            val chapterCount: Int
            if (format == "PDF") {
                title = fallbackTitle
                author = "Tài liệu PDF"
                var pages = 1
                try {
                    android.os.ParcelFileDescriptor.open(destFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        android.graphics.pdf.PdfRenderer(pfd).use { r ->
                            pages = r.pageCount.coerceAtLeast(1)
                            r.openPage(0).use { page ->
                                val w = 320
                                val h = ((page.height.toFloat() / page.width.toFloat()) * w).toInt().coerceAtLeast(200)
                                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                                val canvas = android.graphics.Canvas(bmp)
                                canvas.drawColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val coverFile = File(coversDir, "$id.jpg")
                                coverFile.outputStream().use { out ->
                                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                                }
                                coverPath = coverFile.absolutePath
                            }
                        }
                    }
                } catch (_: Exception) {
                }
                chapterCount = pages
            } else {
                val doc = BookOpener.open(destFile, format, fallbackTitle)
                doc.use {
                    title = it.title.ifBlank { fallbackTitle }
                    author = it.author.ifBlank { "Không rõ tác giả" }
                    chapterCount = it.chapterCount.coerceAtLeast(1)
                    val coverBytes = it.coverBytes
                    if (coverBytes != null && coverBytes.isNotEmpty()) {
                        val coverExt = when {
                            it.coverMimeType?.contains("png") == true -> "png"
                            it.coverMimeType?.contains("gif") == true -> "gif"
                            else -> "jpg"
                        }
                        val coverFile = File(coversDir, "$id.$coverExt")
                        coverFile.writeBytes(coverBytes)
                        coverPath = coverFile.absolutePath
                    }
                }
            }

            val item = BookItem(
                id = id,
                title = title,
                author = author,
                format = format,
                filePath = destFile.absolutePath,
                coverPath = coverPath,
                fileSize = destFile.length(),
                chapterCount = chapterCount,
                addedAt = System.currentTimeMillis()
            )

            val books = loadBooks()
            books.add(0, item)
            saveBooks(books)
            Result.success(item)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getBookById(id: String): BookItem? = loadBooks().firstOrNull { it.id == id }

    fun updateProgress(
        bookId: String,
        chapterIndex: Int,
        scrollFraction: Float,
        chapterCount: Int,
        addSeconds: Long = 0L,
        snippet: String? = null
    ) {
        val books = loadBooks()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx < 0) return
        val count = chapterCount.coerceAtLeast(1)
        val safeChapter = chapterIndex.coerceIn(0, count - 1)
        val safeScroll = scrollFraction.coerceIn(0f, 1f)
        val progress = (((safeChapter + safeScroll) / count.toFloat()) * 100f).toInt().coerceIn(0, 100)
        val existing = books[idx]
        books[idx] = existing.copy(
            chapterCount = count,
            currentChapter = safeChapter,
            scrollFraction = safeScroll,
            overallProgress = progress,
            isFinished = existing.isFinished || progress >= 99,
            totalReadingSeconds = existing.totalReadingSeconds + addSeconds.coerceAtLeast(0L),
            lastSnippet = snippet?.take(64) ?: existing.lastSnippet,
            lastReadAt = System.currentTimeMillis()
        )
        saveBooks(books)
    }

    private fun writeAtomic(file: File, content: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.outputStream().use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun toggleFinished(bookId: String): Boolean {
        val books = loadBooks()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx < 0) return false
        val b = books[idx]
        val next = !b.isFinished
        books[idx] = b.copy(
            isFinished = next,
            overallProgress = if (next) 100 else b.overallProgress.coerceAtMost(95)
        )
        saveBooks(books)
        return next
    }

    fun resetBookProgress(bookId: String) {
        val books = loadBooks()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx < 0) return
        val b = books[idx]
        books[idx] = b.copy(
            currentChapter = 0,
            scrollFraction = 0f,
            overallProgress = 0,
            isFinished = false,
            lastSnippet = "",
            lastReadAt = System.currentTimeMillis()
        )
        saveBooks(books)
    }

    fun updateBookMeta(bookId: String, newTitle: String, newAuthor: String, newShelf: String) {
        val books = loadBooks()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx < 0) return
        val b = books[idx]
        books[idx] = b.copy(
            title = newTitle.trim().ifBlank { b.title },
            author = newAuthor.trim().ifBlank { b.author },
            shelfName = newShelf.trim()
        )
        saveBooks(books)
    }

    fun assignShelf(bookId: String, shelfName: String) {
        val books = loadBooks()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx < 0) return
        books[idx] = books[idx].copy(shelfName = shelfName.trim())
        saveBooks(books)
    }

    fun loadCustomShelves(): MutableList<String> {
        val prefs = context.getSharedPreferences(AccountStore.shelvesPrefsName(context), Context.MODE_PRIVATE)
        val raw = prefs.getString("custom_shelves", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val name = arr.getString(i).trim()
                if (name.isNotEmpty() && !list.contains(name)) list.add(name)
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveCustomShelves(shelves: List<String>) {
        val arr = JSONArray()
        shelves.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { arr.put(it) }
        context.getSharedPreferences(AccountStore.shelvesPrefsName(context), Context.MODE_PRIVATE)
            .edit()
            .putString("custom_shelves", arr.toString())
            .apply()
    }

    fun addCustomShelf(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val shelves = loadCustomShelves()
        if (shelves.none { it.equals(clean, ignoreCase = true) }) {
            shelves.add(clean)
            saveCustomShelves(shelves)
        }
    }

    fun deleteCustomShelf(name: String) {
        val shelves = loadCustomShelves()
        shelves.removeAll { it.equals(name, ignoreCase = true) }
        saveCustomShelves(shelves)
        val books = loadBooks()
        var changed = false
        for (i in books.indices) {
            if (books[i].shelfName.equals(name, ignoreCase = true)) {
                books[i] = books[i].copy(shelfName = "")
                changed = true
            }
        }
        if (changed) saveBooks(books)
    }

    fun deleteBook(bookId: String) {
        val books = loadBooks()
        val target = books.firstOrNull { it.id == bookId } ?: return
        books.removeAll { it.id == bookId }
        saveBooks(books)
        File(target.filePath).delete()
        target.coverPath?.let { File(it).delete() }
        bookmarksFile(bookId).delete()
    }

    private fun bookmarksFile(bookId: String): File = File(baseDir, "bookmarks_$bookId.json")

    fun loadBookmarks(bookId: String): MutableList<BookmarkItem> {
        val file = bookmarksFile(bookId)
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val list = mutableListOf<BookmarkItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    BookmarkItem(
                        id = o.getString("id"),
                        chapterIndex = o.optInt("chapterIndex", 0),
                        scrollFraction = o.optDouble("scrollFraction", 0.0).toFloat(),
                        label = o.optString("label", "Trang đã đánh dấu"),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveBookmarks(bookId: String, items: List<BookmarkItem>) {
        val arr = JSONArray()
        for (b in items) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("chapterIndex", b.chapterIndex)
            o.put("scrollFraction", b.scrollFraction.toDouble())
            o.put("label", b.label)
            o.put("createdAt", b.createdAt)
            arr.put(o)
        }
        writeAtomic(bookmarksFile(bookId), arr.toString())
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun detectFormatFromUri(uri: Uri): String? {
        val mime = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT).orEmpty()
        if (mime.contains("epub")) return "EPUB"
        if (mime.contains("pdf")) return "PDF"
        if (mime.contains("text/plain")) return "TXT"
        if (mime.contains("mobi")) return "MOBI"
        if (mime.contains("prc") || mime.contains("palm")) return "PRC"

        // Sniff header bytes
        return try {
            val buf = ByteArray(68)
            val n = context.contentResolver.openInputStream(uri)?.use { it.read(buf) } ?: 0
            if (n >= 4 && buf[0] == '%'.code.toByte() && buf[1] == 'P'.code.toByte() && buf[2] == 'D'.code.toByte() && buf[3] == 'F'.code.toByte()) {
                "PDF"
            } else if (n >= 2 && buf[0] == 'P'.code.toByte() && buf[1] == 'K'.code.toByte()) {
                "EPUB"
            } else if (n >= 68) {
                val typeStr = String(buf, 60, 8, Charsets.US_ASCII)
                when {
                    typeStr.contains("MOBI") -> "MOBI"
                    typeStr.contains("TEXt") -> "PRC"
                    else -> null
                }
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
