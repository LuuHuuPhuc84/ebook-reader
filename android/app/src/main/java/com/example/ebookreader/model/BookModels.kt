package com.example.ebookreader.model

import java.io.Closeable

data class BookItem(
    val id: String,
    val title: String,
    val author: String,
    val format: String, // EPUB, MOBI, PRC, PDF, TXT
    val filePath: String,
    val coverPath: String? = null,
    val fileSize: Long = 0L,
    val chapterCount: Int = 1,
    val currentChapter: Int = 0,
    val scrollFraction: Float = 0f, // 0..1 within current chapter
    val overallProgress: Int = 0, // 0..100
    val isFinished: Boolean = false,
    val shelfName: String = "",
    val totalReadingSeconds: Long = 0L,
    val lastSnippet: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L
)

data class BookmarkItem(
    val id: String,
    val chapterIndex: Int,
    val scrollFraction: Float,
    val label: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class TocEntry(
    val title: String,
    val chapterIndex: Int,
    val fragment: String? = null,
    val depth: Int = 0
)

data class BookResource(
    val bytes: ByteArray,
    val mimeType: String
)

interface BookDocument : Closeable {
    val title: String
    val author: String
    val format: String
    val chapterCount: Int
    val toc: List<TocEntry>
    val coverBytes: ByteArray?
    val coverMimeType: String?

    /** Returns a virtual URL path (e.g. "OEBPS/ch1.xhtml" or "chapter/0.html") for the chapter. */
    fun getChapterPath(index: Int): String

    /** Finds chapter index matching a virtual URL path, or -1 if not a chapter. */
    fun findChapterIndex(path: String): Int = -1

    /** Returns chapter HTML/XHTML bytes plus MIME type. */
    fun getChapterResource(index: Int): BookResource?

    /** Returns an arbitrary resource (image, CSS, font, chapter) by normalized path. */
    fun getResource(path: String): BookResource?

    /** Plain text extracted from a chapter (for fast in-book search). */
    fun getChapterPlainText(index: Int): String
}

enum class ReaderTheme(
    val id: String,
    val displayName: String,
    val bgHex: String,
    val textHex: String,
    val linkHex: String,
    val isDark: Boolean
) {
    LIGHT("light", "Sáng", "#FFFFFF", "#1F2329", "#2563EB", false),
    SEPIA("sepia", "Sepia", "#F4ECD8", "#433422", "#8B4513", false),
    GRAY("gray", "Xám dịu", "#E6E7EB", "#26292E", "#1D4ED8", false),
    DARK("dark", "Tối", "#0E0F12", "#8E939C", "#5B8AD6", true);

    companion object {
        fun fromId(id: String?): ReaderTheme = values().firstOrNull { it.id == id } ?: SEPIA
    }
}

enum class ReaderFont(val id: String, val displayName: String, val cssFamily: String) {
    SERIF("serif", "Serif", "Georgia, 'Noto Serif', 'Times New Roman', serif"),
    SANS("sans", "Sans-serif", "'Roboto', 'Noto Sans', Arial, sans-serif"),
    MONO("mono", "Monospace", "'Roboto Mono', monospace");

    companion object {
        fun fromId(id: String?): ReaderFont = values().firstOrNull { it.id == id } ?: SERIF
    }
}

enum class ScrollMode(val id: String, val displayName: String) {
    VERTICAL("vertical", "Cuộn dọc"),
    PAGED_HORIZONTAL("paged_h", "Lật ngang"),
    VERTICAL_PAGE("paged_v", "Từng trang dọc");

    companion object {
        fun fromId(id: String?): ScrollMode = values().firstOrNull { it.id == id } ?: VERTICAL
    }
}

data class ReaderPrefs(
    val theme: ReaderTheme = ReaderTheme.SEPIA,
    val font: ReaderFont = ReaderFont.SERIF,
    val fontSizeSp: Int = 18,
    val lineHeight: Float = 1.15f,
    val marginDp: Int = 6,
    val justify: Boolean = true,
    val pagedMode: Boolean = true,
    val scrollMode: ScrollMode = ScrollMode.PAGED_HORIZONTAL,
    val keepScreenOn: Boolean = true,
    val lockOrientation: Boolean = false,
    val useFullScreenCutout: Boolean = true,
    val brightness: Float = -1f, // -1 = system default
    val volumeKeysTurnPage: Boolean = true,
    val ttsSpeed: Float = 1.0f,
    val ttsLanguage: String = "vi-VN", // vi-VN, en-US, zh-CN, ja-JP, ko-KR, auto
    val ttsVoiceName: String = "",
    val stopTtsOnSwipe: Boolean = true
)
