package com.example.ebookreader.data

import android.content.Context
import com.example.ebookreader.model.ReaderFont
import com.example.ebookreader.model.ReaderPrefs
import com.example.ebookreader.model.ReaderTheme

class ReaderPrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("reader_prefs", Context.MODE_PRIVATE)

    fun load(): ReaderPrefs {
        return ReaderPrefs(
            theme = ReaderTheme.fromId(prefs.getString("theme", ReaderTheme.SEPIA.id)),
            font = ReaderFont.fromId(prefs.getString("font", ReaderFont.SERIF.id)),
            fontSizeSp = prefs.getInt("fontSizeSp", 18).coerceIn(14, 32),
            lineHeight = prefs.getFloat("lineHeight", 1.65f).coerceIn(1.2f, 2.4f),
            marginDp = prefs.getInt("marginDp", 18).coerceIn(8, 42),
            justify = prefs.getBoolean("justify", true),
            pagedMode = prefs.getBoolean("pagedMode", false),
            keepScreenOn = prefs.getBoolean("keepScreenOn", true),
            brightness = prefs.getFloat("brightness", -1f),
            volumeKeysTurnPage = prefs.getBoolean("volumeKeysTurnPage", true)
        )
    }

    fun save(p: ReaderPrefs) {
        prefs.edit()
            .putString("theme", p.theme.id)
            .putString("font", p.font.id)
            .putInt("fontSizeSp", p.fontSizeSp)
            .putFloat("lineHeight", p.lineHeight)
            .putInt("marginDp", p.marginDp)
            .putBoolean("justify", p.justify)
            .putBoolean("pagedMode", p.pagedMode)
            .putBoolean("keepScreenOn", p.keepScreenOn)
            .putFloat("brightness", p.brightness)
            .putBoolean("volumeKeysTurnPage", p.volumeKeysTurnPage)
            .apply()
    }
}
