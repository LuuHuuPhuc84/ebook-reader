package com.example.ebookreader.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class SyncResult(
    val uploadedBooks: Int,
    val mergedProgress: Int,
    val message: String
)

class SyncManager(private val context: Context) {

    private val repo = BookRepository(context)
    private val filesDir: File get() = AccountStore.profileDir(context)
    private val booksDir: File get() = File(filesDir, "books").apply { mkdirs() }
    private val coversDir: File get() = File(filesDir, "covers").apply { mkdirs() }

    /** Builds a portable JSON snapshot of library metadata, shelves, and bookmarks. */
    fun buildStateJson(): JSONObject {
        val books = repo.loadBooks()
        val booksArr = JSONArray()
        val bookmarksObj = JSONObject()

        for (b in books) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("title", b.title)
            o.put("author", b.author)
            o.put("format", b.format)
            o.put("fileName", File(b.filePath).name)
            o.put("coverFileName", b.coverPath?.let { File(it).name } ?: "")
            o.put("fileSize", b.fileSize)
            o.put("chapterCount", b.chapterCount)
            o.put("currentChapter", b.currentChapter)
            o.put("scrollFraction", b.scrollFraction.toDouble())
            o.put("overallProgress", b.overallProgress)
            o.put("isFinished", b.isFinished)
            o.put("shelfName", b.shelfName)
            o.put("totalReadingSeconds", b.totalReadingSeconds)
            o.put("addedAt", b.addedAt)
            o.put("lastReadAt", b.lastReadAt)
            booksArr.put(o)

            val bms = repo.loadBookmarks(b.id)
            if (bms.isNotEmpty()) {
                val bmArr = JSONArray()
                for (bm in bms) {
                    val bo = JSONObject()
                    bo.put("id", bm.id)
                    bo.put("chapterIndex", bm.chapterIndex)
                    bo.put("scrollFraction", bm.scrollFraction.toDouble())
                    bo.put("label", bm.label)
                    bo.put("createdAt", bm.createdAt)
                    bmArr.put(bo)
                }
                bookmarksObj.put(b.id, bmArr)
            }
        }

        val shelvesArr = JSONArray()
        repo.loadCustomShelves().forEach { shelvesArr.put(it) }

        return JSONObject().apply {
            put("version", 1)
            put("updatedAt", System.currentTimeMillis())
            put("books", booksArr)
            put("shelves", shelvesArr)
            put("bookmarks", bookmarksObj)
        }
    }

    /** Merges a remote state JSON into local books/shelves/bookmarks (newest lastReadAt wins). */
    fun mergeStateJson(remote: JSONObject): Int {
        var mergedCount = 0
        val localBooks = repo.loadBooks()
        val remoteShelves = remote.optJSONArray("shelves")
        if (remoteShelves != null) {
            val localShelves = repo.loadCustomShelves()
            for (i in 0 until remoteShelves.length()) {
                val name = remoteShelves.optString(i).trim()
                if (name.isNotEmpty() && localShelves.none { it.equals(name, ignoreCase = true) }) {
                    localShelves.add(name)
                }
            }
            repo.saveCustomShelves(localShelves)
        }

        val remoteBooks = remote.optJSONArray("books") ?: JSONArray()
        for (i in 0 until remoteBooks.length()) {
            val ro = remoteBooks.getJSONObject(i)
            val id = ro.optString("id")
            val rTitle = ro.optString("title")
            val rLastRead = ro.optLong("lastReadAt", 0L)

            val localIdx = localBooks.indexOfFirst {
                it.id == id || (rTitle.isNotBlank() && it.title.equals(rTitle, ignoreCase = true) && it.format.equals(ro.optString("format"), true))
            }
            if (localIdx >= 0) {
                val local = localBooks[localIdx]
                val rSecs = ro.optLong("totalReadingSeconds", 0L)
                val takeRemoteProgress = rLastRead > local.lastReadAt
                localBooks[localIdx] = local.copy(
                    currentChapter = if (takeRemoteProgress) ro.optInt("currentChapter", local.currentChapter) else local.currentChapter,
                    scrollFraction = if (takeRemoteProgress) ro.optDouble("scrollFraction", local.scrollFraction.toDouble()).toFloat() else local.scrollFraction,
                    overallProgress = if (takeRemoteProgress) ro.optInt("overallProgress", local.overallProgress) else local.overallProgress,
                    isFinished = local.isFinished || ro.optBoolean("isFinished", false),
                    shelfName = local.shelfName.ifBlank { ro.optString("shelfName", "") },
                    totalReadingSeconds = maxOf(local.totalReadingSeconds, rSecs),
                    lastReadAt = maxOf(local.lastReadAt, rLastRead)
                )
                mergedCount++
            }
        }
        repo.saveBooks(localBooks)

        // Merge bookmarks
        val remoteBms = remote.optJSONObject("bookmarks")
        if (remoteBms != null) {
            val keys = remoteBms.keys()
            while (keys.hasNext()) {
                val bookId = keys.next()
                val arr = remoteBms.optJSONArray(bookId) ?: continue
                val existing = repo.loadBookmarks(bookId)
                var changed = false
                for (i in 0 until arr.length()) {
                    val bo = arr.getJSONObject(i)
                    val bmId = bo.optString("id")
                    if (existing.none { it.id == bmId }) {
                        existing.add(
                            com.example.ebookreader.model.BookmarkItem(
                                id = bmId,
                                chapterIndex = bo.optInt("chapterIndex", 0),
                                scrollFraction = bo.optDouble("scrollFraction", 0.0).toFloat(),
                                label = bo.optString("label", "Trang đánh dấu"),
                                createdAt = bo.optLong("createdAt", System.currentTimeMillis())
                            )
                        )
                        changed = true
                    }
                }
                if (changed) repo.saveBookmarks(bookId, existing)
            }
        }
        return mergedCount
    }

    /** Export backup ZIP (can be saved directly to Google Drive via Android SAF!). */
    fun exportBackupZip(outputStream: OutputStream, includeBooks: Boolean): Int {
        var fileCount = 0
        ZipOutputStream(outputStream).use { zos ->
            val stateBytes = buildStateJson().toString(2).toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry("state.json"))
            zos.write(stateBytes)
            zos.closeEntry()
            fileCount++

            if (includeBooks) {
                coversDir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        zos.putNextEntry(ZipEntry("covers/${f.name}"))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        fileCount++
                    }
                }
                booksDir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        zos.putNextEntry(ZipEntry("books/${f.name}"))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        fileCount++
                    }
                }
            }
        }
        return fileCount
    }

    /** Import backup ZIP and restore books, covers, shelves, progress, and bookmarks. */
    fun importBackupZip(inputStream: InputStream): Int {
        var stateJson: JSONObject? = null
        var restoredFiles = 0

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!entry.isDirectory) {
                    when {
                        name == "state.json" -> {
                            val txt = zis.readBytes().toString(Charsets.UTF_8)
                            stateJson = JSONObject(txt)
                        }
                        name.startsWith("books/") -> {
                            val fileName = name.substringAfterLast('/')
                            if (fileName.isNotBlank()) {
                                val dest = File(booksDir, fileName)
                                dest.outputStream().use { zis.copyTo(it) }
                                restoredFiles++
                            }
                        }
                        name.startsWith("covers/") -> {
                            val fileName = name.substringAfterLast('/')
                            if (fileName.isNotBlank()) {
                                val dest = File(coversDir, fileName)
                                dest.outputStream().use { zis.copyTo(it) }
                                restoredFiles++
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val remote = stateJson ?: return restoredFiles

        // If backup included book files that aren't in local library yet, add them
        val localBooks = repo.loadBooks()
        val remoteBooks = remote.optJSONArray("books") ?: JSONArray()
        var addedBooks = 0
        for (i in 0 until remoteBooks.length()) {
            val ro = remoteBooks.getJSONObject(i)
            val id = ro.optString("id")
            val fileName = ro.optString("fileName")
            val coverFileName = ro.optString("coverFileName")
            val bookFile = File(booksDir, fileName)
            if (fileName.isNotBlank() && bookFile.exists() && localBooks.none { it.id == id }) {
                val coverFile = if (coverFileName.isNotBlank()) File(coversDir, coverFileName) else null
                localBooks.add(
                    com.example.ebookreader.model.BookItem(
                        id = id,
                        title = ro.optString("title", "Sách"),
                        author = ro.optString("author", "Không rõ tác giả"),
                        format = ro.optString("format", "EPUB"),
                        filePath = bookFile.absolutePath,
                        coverPath = coverFile?.takeIf { it.exists() }?.absolutePath,
                        fileSize = bookFile.length(),
                        chapterCount = ro.optInt("chapterCount", 1),
                        currentChapter = ro.optInt("currentChapter", 0),
                        scrollFraction = ro.optDouble("scrollFraction", 0.0).toFloat(),
                        overallProgress = ro.optInt("overallProgress", 0),
                        isFinished = ro.optBoolean("isFinished", false),
                        shelfName = ro.optString("shelfName", ""),
                        totalReadingSeconds = ro.optLong("totalReadingSeconds", 0L),
                        addedAt = ro.optLong("addedAt", System.currentTimeMillis()),
                        lastReadAt = ro.optLong("lastReadAt", 0L)
                    )
                )
                addedBooks++
            }
        }
        repo.saveBooks(localBooks)
        val merged = mergeStateJson(remote)
        return maxOf(restoredFiles, addedBooks + merged)
    }

    /**
     * Direct Google Drive API v3 sync using a VISIBLE folder:
     *   My Drive / eBoox Lite /
     *     - ebook_reader_state.json (metadata, shelves, progress, bookmarks)
     *     - books / <bookId>.<ext> (actual epub/mobi/prc files)
     */
    fun syncWithGoogleDrive(accessToken: String): SyncResult {
        val rootFolderId = findOrCreateFolder(accessToken, "eBoox Lite", parentId = null)
        val booksFolderId = findOrCreateFolder(accessToken, "books", parentId = rootFolderId)
        val stateFileName = "ebook_reader_state.json"

        // 1. Download & merge remote state JSON if present
        val existingStateId = findFileInFolder(accessToken, stateFileName, rootFolderId)
        var merged = 0
        var remoteBooksArr = JSONArray()
        if (existingStateId != null) {
            val remoteText = downloadDriveFile(accessToken, existingStateId)
            if (!remoteText.isNullOrBlank()) {
                val remoteJson = JSONObject(remoteText)
                remoteBooksArr = remoteJson.optJSONArray("books") ?: JSONArray()
                merged = mergeStateJson(remoteJson)
            }
        }

        // 2. Download missing book files from Drive -> local
        val driveBookFiles = listFilesInFolder(accessToken, booksFolderId)
        val localBooks = repo.loadBooks()
        var downloadedCount = 0
        for (i in 0 until remoteBooksArr.length()) {
            val ro = remoteBooksArr.getJSONObject(i)
            val id = ro.optString("id")
            val fileName = ro.optString("fileName")
            if (fileName.isBlank()) continue
            val destFile = File(booksDir, fileName)
            val driveFileId = driveBookFiles[fileName]
            if (!destFile.exists() && driveFileId != null) {
                if (downloadDriveFileToLocal(accessToken, driveFileId, destFile)) {
                    downloadedCount++
                    if (localBooks.none { it.id == id }) {
                        localBooks.add(
                            com.example.ebookreader.model.BookItem(
                                id = id,
                                title = ro.optString("title", "Sách"),
                                author = ro.optString("author", "Không rõ tác giả"),
                                format = ro.optString("format", "EPUB"),
                                filePath = destFile.absolutePath,
                                fileSize = destFile.length(),
                                chapterCount = ro.optInt("chapterCount", 1),
                                currentChapter = ro.optInt("currentChapter", 0),
                                scrollFraction = ro.optDouble("scrollFraction", 0.0).toFloat(),
                                overallProgress = ro.optInt("overallProgress", 0),
                                isFinished = ro.optBoolean("isFinished", false),
                                shelfName = ro.optString("shelfName", ""),
                                totalReadingSeconds = ro.optLong("totalReadingSeconds", 0L),
                                addedAt = ro.optLong("addedAt", System.currentTimeMillis()),
                                lastReadAt = ro.optLong("lastReadAt", 0L)
                            )
                        )
                    }
                }
            }
        }
        if (downloadedCount > 0) repo.saveBooks(localBooks)

        // 3. Upload local book files that aren't in Drive yet
        var uploadedCount = 0
        for (b in repo.loadBooks()) {
            val f = File(b.filePath)
            if (f.exists() && !driveBookFiles.containsKey(f.name)) {
                val mime = when (b.format.uppercase()) {
                    "EPUB" -> "application/epub+zip"
                    "MOBI" -> "application/x-mobipocket-ebook"
                    "PDF" -> "application/pdf"
                    "TXT" -> "text/plain"
                    else -> "application/octet-stream"
                }
                uploadBinaryToFolder(accessToken, f.name, booksFolderId, mime, f.readBytes())
                uploadedCount++
            }
        }

        // 4. Upload merged state JSON
        val mergedState = buildStateJson().toString(2).toByteArray(Charsets.UTF_8)
        if (existingStateId != null) {
            updateDriveFile(accessToken, existingStateId, mergedState)
        } else {
            createFileInFolder(accessToken, stateFileName, rootFolderId, "application/json; charset=UTF-8", mergedState)
        }

        val total = repo.loadBooks().size
        return SyncResult(
            uploadedBooks = uploadedCount,
            mergedProgress = merged,
            message = "Đồng bộ xong thư mục \"eBoox Lite\" trên Drive! ($total cuốn, tải lên +$uploadedCount, tải về +$downloadedCount)"
        )
    }

    private fun findOrCreateFolder(token: String, name: String, parentId: String?): String {
        val parentQuery = if (parentId != null) " and '$parentId' in parents" else " and 'root' in parents"
        val q = java.net.URLEncoder.encode(
            "name='$name' and mimeType='application/vnd.google-apps.folder' and trashed=false$parentQuery",
            "UTF-8"
        )
        val url = URL("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id,name)")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Google Drive API lỗi HTTP ${conn.responseCode}")
            }
            val files = JSONObject(readStream(conn.inputStream)).optJSONArray("files")
            if (files != null && files.length() > 0) {
                return files.getJSONObject(0).getString("id")
            }
        } finally {
            conn.disconnect()
        }

        // Create folder
        val createUrl = URL("https://www.googleapis.com/drive/v3/files")
        val c2 = (createUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        return try {
            val meta = JSONObject().apply {
                put("name", name)
                put("mimeType", "application/vnd.google-apps.folder")
                if (parentId != null) put("parents", JSONArray().put(parentId))
            }
            c2.outputStream.use { it.write(meta.toString().toByteArray(Charsets.UTF_8)) }
            if (c2.responseCode !in 200..299) {
                throw IllegalStateException("Không tạo được thư mục \"$name\" trên Drive (HTTP ${c2.responseCode})")
            }
            JSONObject(readStream(c2.inputStream)).getString("id")
        } finally {
            c2.disconnect()
        }
    }

    private fun findFileInFolder(token: String, name: String, parentId: String): String? {
        val q = java.net.URLEncoder.encode(
            "name='$name' and '$parentId' in parents and trashed=false",
            "UTF-8"
        )
        val url = URL("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id,name)")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val files = JSONObject(readStream(conn.inputStream)).optJSONArray("files")
            if (files != null && files.length() > 0) files.getJSONObject(0).optString("id") else null
        } finally {
            conn.disconnect()
        }
    }

    private fun listFilesInFolder(token: String, parentId: String): Map<String, String> {
        val q = java.net.URLEncoder.encode("'$parentId' in parents and trashed=false", "UTF-8")
        val url = URL("https://www.googleapis.com/drive/v3/files?q=$q&pageSize=200&fields=files(id,name)")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        return try {
            if (conn.responseCode !in 200..299) return emptyMap()
            val files = JSONObject(readStream(conn.inputStream)).optJSONArray("files") ?: return emptyMap()
            val map = HashMap<String, String>()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                map[f.optString("name")] = f.optString("id")
            }
            map
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadDriveFile(token: String, fileId: String): String? {
        val url = URL("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        return try {
            if (conn.responseCode in 200..299) readStream(conn.inputStream) else null
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadDriveFileToLocal(token: String, fileId: String, dest: File): Boolean {
        val url = URL("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 60_000
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                true
            } else false
        } finally {
            conn.disconnect()
        }
    }

    private fun updateDriveFile(token: String, fileId: String, bytes: ByteArray) {
        val url = URL("https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PATCH"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Cập nhật Drive thất bại (HTTP ${conn.responseCode})")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun uploadBinaryToFolder(token: String, name: String, parentId: String, mimeType: String, bytes: ByteArray) {
        createFileInFolder(token, name, parentId, mimeType, bytes)
    }

    private fun createFileInFolder(token: String, name: String, parentId: String, contentType: String, bytes: ByteArray) {
        val boundary = "===eboox_lite_${System.currentTimeMillis()}==="
        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            connectTimeout = 15_000
            readTimeout = 60_000
        }
        try {
            val meta = JSONObject().apply {
                put("name", name)
                put("parents", JSONArray().put(parentId))
            }.toString()

            conn.outputStream.use { out ->
                val header = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: $contentType\r\n\r\n"
                val footer = "\r\n--$boundary--\r\n"
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(bytes)
                out.write(footer.toByteArray(Charsets.UTF_8))
            }
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Tải file \"$name\" lên Drive thất bại (HTTP ${conn.responseCode})")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readStream(stream: InputStream): String {
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }
}
