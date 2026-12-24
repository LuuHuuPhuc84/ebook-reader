package com.example.ebookreader.parser

import com.example.ebookreader.model.BookDocument
import java.io.File
import java.util.Locale

object BookOpener {
    fun open(file: File, format: String, fallbackTitle: String): BookDocument {
        val fmt = format.uppercase(Locale.ROOT)
        return when (fmt) {
            "EPUB" -> EpubDocument(file, fallbackTitle)
            "MOBI", "PRC" -> MobiDocument(file, fallbackTitle, fmt)
            "TXT" -> TxtDocument(file, fallbackTitle)
            else -> {
                // Auto-detect by magic bytes (PK = ZIP/EPUB)
                val header = ByteArray(4)
                val read = file.inputStream().use { it.read(header) }
                if (read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) {
                    EpubDocument(file, fallbackTitle)
                } else {
                    MobiDocument(file, fallbackTitle, "MOBI")
                }
            }
        }
    }
}
