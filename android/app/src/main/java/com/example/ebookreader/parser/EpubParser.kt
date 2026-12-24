package com.example.ebookreader.parser

import android.util.Xml
import com.example.ebookreader.model.BookDocument
import com.example.ebookreader.model.BookResource
import com.example.ebookreader.model.TocEntry
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class EpubDocument(file: File, fallbackTitle: String) : BookDocument {
    private val zip = ZipFile(file)
    private val zipLock = Any()
    private val entryMap = HashMap<String, ZipEntry>()

    override var title: String = fallbackTitle
        private set
    override var author: String = "Không rõ tác giả"
        private set
    override val format: String = "EPUB"
    override var coverBytes: ByteArray? = null
        private set
    override var coverMimeType: String? = null
        private set

    private val spinePaths = mutableListOf<String>()
    private val spineIndexMap = HashMap<String, Int>()
    private val manifestMap = HashMap<String, ManifestItem>()
    private val tocEntries = mutableListOf<TocEntry>()
    private var pendingCoverMetaId: String? = null
    private var pendingNavHref: String? = null
    private var pendingNcxId: String? = null

    override val chapterCount: Int
        get() = spinePaths.size.coerceAtLeast(1)

    override val toc: List<TocEntry>
        get() = tocEntries

    private data class ManifestItem(
        val id: String,
        val href: String, // resolved full zip path
        val mediaType: String,
        val properties: String
    )

    init {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (!e.isDirectory) {
                val norm = normalizePath(e.name)
                entryMap[norm] = e
                entryMap[norm.lowercase(Locale.ROOT)] = e
            }
        }

        val opfPath = findOpfPath()
        if (opfPath != null) {
            parseOpf(opfPath)
        }

        if (spinePaths.isEmpty()) {
            // Fallback: pick all html/xhtml files sorted alphabetically
            val fallbackChapters = entryMap.values
                .distinctBy { it.name }
                .map { normalizePath(it.name) }
                .filter { p ->
                    val l = p.lowercase(Locale.ROOT)
                    l.endsWith(".xhtml") || l.endsWith(".html") || l.endsWith(".htm")
                }
                .sorted()
            spinePaths.addAll(fallbackChapters)
        }
        rebuildSpineIndex()

        // Prefer EPUB3 Nav, then NCX (parsed AFTER spineIndexMap is built for O(1) lookups on huge EPUBs!)
        pendingNavHref?.let { parseNavToc(it) }
        if (tocEntries.isEmpty()) {
            pendingNcxId?.let { id -> manifestMap[id]?.href?.let { parseNcxToc(it) } }
        }

        if (tocEntries.isEmpty()) {
            spinePaths.forEachIndexed { idx, path ->
                val base = path.substringAfterLast('/').substringBeforeLast('.')
                tocEntries.add(TocEntry(title = if (base.isNotBlank()) base else "Chương ${idx + 1}", chapterIndex = idx))
            }
        }

        loadCover()
    }

    private fun findOpfPath(): String? {
        val container = getZipEntry("META-INF/container.xml") ?: return null
        return try {
            zip.getInputStream(container).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name.substringAfter(':').equals("rootfile", true)) {
                        val fullPath = parser.getAttributeValue(null, "full-path")
                        if (!fullPath.isNullOrBlank()) return normalizePath(fullPath)
                    }
                    event = parser.next()
                }
                null
            }
        } catch (_: Exception) {
            entryMap.values.firstOrNull { it.name.endsWith(".opf", true) }?.name?.let { normalizePath(it) }
        }
    }

    private fun parseOpf(opfPath: String) {
        val opfEntry = getZipEntry(opfPath) ?: return
        val opfDir = if (opfPath.contains('/')) opfPath.substringBeforeLast('/') else ""
        var coverMetaId: String? = null
        var ncxId: String? = null
        var navHref: String? = null
        var parsedTitle = ""
        val creators = mutableListOf<String>()

        try {
            zip.getInputStream(opfEntry).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                var inTag = ""

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                            inTag = local
                            when (local) {
                                "meta" -> {
                                    val name = parser.getAttributeValue(null, "name")
                                    val content = parser.getAttributeValue(null, "content")
                                    if (name.equals("cover", true) && !content.isNullOrBlank()) {
                                        coverMetaId = content.trim()
                                    }
                                }
                                "item" -> {
                                    val id = parser.getAttributeValue(null, "id").orEmpty()
                                    val rawHref = parser.getAttributeValue(null, "href").orEmpty()
                                    val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                                    val props = parser.getAttributeValue(null, "properties").orEmpty()
                                    if (id.isNotBlank() && rawHref.isNotBlank()) {
                                        val resolved = resolvePath(opfDir, rawHref)
                                        manifestMap[id] = ManifestItem(id, resolved, mediaType, props)
                                        if (props.contains("nav", true)) {
                                            navHref = resolved
                                        }
                                        if (mediaType.equals("application/x-dtbncx+xml", true)) {
                                            ncxId = id
                                        }
                                    }
                                }
                                "spine" -> {
                                    val tocAttr = parser.getAttributeValue(null, "toc")
                                    if (!tocAttr.isNullOrBlank()) ncxId = tocAttr
                                }
                                "itemref" -> {
                                    val idref = parser.getAttributeValue(null, "idref")
                                    val item = if (idref != null) manifestMap[idref] else null
                                    if (item != null && getZipEntry(item.href) != null) {
                                        spinePaths.add(item.href)
                                    }
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            val text = parser.text?.trim().orEmpty()
                            if (text.isNotEmpty()) {
                                if (inTag == "title" && parsedTitle.isBlank()) {
                                    parsedTitle = text
                                } else if (inTag == "creator") {
                                    creators.add(text)
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            inTag = ""
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (_: Exception) {
            // Keep whatever was parsed
        }

        if (parsedTitle.isNotBlank()) title = parsedTitle
        if (creators.isNotEmpty()) author = creators.joinToString(", ")

        // Parse cover later in loadCover() using coverMetaId
        pendingCoverMetaId = coverMetaId
        pendingNavHref = navHref
        pendingNcxId = ncxId
    }

    private fun rebuildSpineIndex() {
        spineIndexMap.clear()
        spinePaths.forEachIndexed { idx, p ->
            val norm = normalizePath(p).lowercase(Locale.ROOT)
            spineIndexMap[norm] = idx
            val base = norm.substringAfterLast('/')
            if (!spineIndexMap.containsKey(base)) {
                spineIndexMap[base] = idx
            }
        }
    }

    private fun loadCover() {
        val candidates = mutableListOf<ManifestItem>()
        pendingCoverMetaId?.let { id -> manifestMap[id]?.let { candidates.add(it) } }
        manifestMap.values.filter { it.properties.contains("cover-image", true) }.forEach { candidates.add(it) }
        manifestMap.values.filter {
            it.mediaType.startsWith("image/", true) &&
                (it.id.contains("cover", true) || it.href.contains("cover", true))
        }.forEach { candidates.add(it) }

        for (item in candidates) {
            val entry = getZipEntry(item.href) ?: continue
            if (item.mediaType.startsWith("image/", true) || isImagePath(item.href)) {
                try {
                    coverBytes = zip.getInputStream(entry).use { it.readBytes() }
                    coverMimeType = if (item.mediaType.startsWith("image/", true)) item.mediaType else guessMimeType(item.href)
                    return
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun parseNavToc(navPath: String) {
        val entry = getZipEntry(navPath) ?: return
        val navDir = if (navPath.contains('/')) navPath.substringBeforeLast('/') else ""
        try {
            zip.getInputStream(entry).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                var inTocNav = false
                var currentHref: String? = null
                val currentLabel = StringBuilder()
                var olDepth = -1

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                            if (local == "nav") {
                                val epubType = parser.getAttributeValue(null, "epub:type")
                                    ?: parser.getAttributeValue(null, "type")
                                if (epubType == null || epubType.contains("toc", true)) {
                                    inTocNav = true
                                }
                            } else if (inTocNav && local == "ol") {
                                olDepth++
                            } else if (inTocNav && local == "a") {
                                currentHref = parser.getAttributeValue(null, "href")
                                currentLabel.setLength(0)
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (inTocNav && currentHref != null) {
                                currentLabel.append(parser.text.orEmpty())
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                            if (inTocNav && local == "a" && currentHref != null) {
                                val label = currentLabel.toString().replace(Regex("\\s+"), " ").trim()
                                if (label.isNotEmpty()) {
                                    addTocEntry(label, navDir, currentHref!!, olDepth.coerceAtLeast(0))
                                }
                                currentHref = null
                            } else if (inTocNav && local == "ol") {
                                olDepth--
                            } else if (local == "nav" && inTocNav) {
                                inTocNav = false
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun parseNcxToc(ncxPath: String) {
        val entry = getZipEntry(ncxPath) ?: return
        val ncxDir = if (ncxPath.contains('/')) ncxPath.substringBeforeLast('/') else ""
        try {
            zip.getInputStream(entry).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                var depth = -1
                var inNavLabel = false
                var inText = false
                var labelText = ""

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                            when (local) {
                                "navpoint" -> {
                                    depth++
                                    labelText = ""
                                }
                                "navlabel" -> inNavLabel = true
                                "text" -> if (inNavLabel) inText = true
                                "content" -> {
                                    val src = parser.getAttributeValue(null, "src")
                                    if (!src.isNullOrBlank() && labelText.isNotBlank()) {
                                        addTocEntry(labelText, ncxDir, src, depth.coerceAtLeast(0))
                                        labelText = ""
                                    }
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (inText) {
                                labelText += parser.text.orEmpty()
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val local = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                            when (local) {
                                "text" -> {
                                    inText = false
                                    labelText = labelText.replace(Regex("\\s+"), " ").trim()
                                }
                                "navlabel" -> inNavLabel = false
                                "navpoint" -> depth--
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun addTocEntry(label: String, baseDir: String, rawHref: String, depth: Int) {
        val parts = rawHref.split('#', limit = 2)
        val filePart = parts[0]
        val frag = parts.getOrNull(1)?.let { decodeUrlSafe(it) }?.takeIf { it.isNotBlank() }
        val resolved = resolvePath(baseDir, filePart).lowercase(Locale.ROOT)
        val spineIdx = spineIndexMap[resolved]
            ?: spineIndexMap[resolved.substringAfterLast('/')]
            ?: -1
        if (spineIdx >= 0) {
            tocEntries.add(TocEntry(label, spineIdx, frag, depth))
        }
    }

    override fun getChapterPath(index: Int): String {
        if (spinePaths.isEmpty()) return "empty.html"
        return spinePaths[index.coerceIn(0, spinePaths.lastIndex)]
    }

    override fun findChapterIndex(path: String): Int {
        val clean = normalizePath(decodeUrlSafe(path.substringBefore('#').substringBefore('?'))).lowercase(Locale.ROOT)
        return spineIndexMap[clean]
            ?: spineIndexMap[clean.substringAfterLast('/')]
            ?: -1
    }

    override fun getChapterResource(index: Int): BookResource? {
        if (spinePaths.isEmpty()) {
            val html = "<html><body><p>Không tìm thấy nội dung trong file EPUB này.</p></body></html>"
            return BookResource(html.toByteArray(Charsets.UTF_8), "text/html")
        }
        val path = getChapterPath(index)
        val res = getResource(path) ?: return null
        return BookResource(res.bytes, "text/html")
    }

    override fun getResource(path: String): BookResource? {
        val clean = normalizePath(decodeUrlSafe(path.substringBefore('#').substringBefore('?')))
        val entry = getZipEntry(clean) ?: return null
        return try {
            val bytes = synchronized(zipLock) {
                zip.getInputStream(entry).use(InputStream::readBytes)
            }
            BookResource(bytes, guessMimeType(clean))
        } catch (_: Exception) {
            null
        }
    }

    override fun getChapterPlainText(index: Int): String {
        val res = getChapterResource(index) ?: return ""
        return stripHtml(String(res.bytes, Charsets.UTF_8))
    }

    private fun getZipEntry(path: String): ZipEntry? {
        val norm = normalizePath(path)
        return entryMap[norm] ?: entryMap[norm.lowercase(Locale.ROOT)]
    }

    override fun close() {
        synchronized(zipLock) {
            try {
                zip.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        fun normalizePath(raw: String): String {
            val s = raw.replace('\\', '/').trimStart('/')
            val parts = ArrayDeque<String>()
            for (seg in s.split('/')) {
                when {
                    seg.isEmpty() || seg == "." -> {}
                    seg == ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(seg)
                }
            }
            return parts.joinToString("/")
        }

        fun resolvePath(baseDir: String, relativeHref: String): String {
            val decoded = decodeUrlSafe(relativeHref.substringBefore('#').substringBefore('?'))
            return if (baseDir.isBlank()) normalizePath(decoded) else normalizePath("$baseDir/$decoded")
        }

        private fun decodeUrlSafe(s: String): String {
            return try {
                URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
            } catch (_: Exception) {
                s
            }
        }

        fun isImagePath(path: String): Boolean {
            val l = path.lowercase(Locale.ROOT)
            return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") ||
                l.endsWith(".gif") || l.endsWith(".webp") || l.endsWith(".svg")
        }

        fun guessMimeType(path: String): String {
            return when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "xhtml", "html", "htm" -> "text/html"
                "css" -> "text/css"
                "js" -> "application/javascript"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "xml", "opf", "ncx" -> "application/xml"
                else -> "application/octet-stream"
            }
        }

        fun stripHtml(html: String): String {
            return html
                .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?s)<[^>]+>"), " ")
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }
}
