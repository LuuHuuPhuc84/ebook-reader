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
            lineHeight = prefs.getFloat("lineHeight", 1.15f).coerceIn(1.0f, 2.0f),
            marginDp = prefs.getInt("marginDp", 6).coerceIn(4, 32),
            justify = prefs.getBoolean("justify", true),
            pagedMode = prefs.getBoolean("pagedMode", false),
            keepScreenOn = prefs.getBoolean("keepScreenOn", true),
            lockOrientation = prefs.getBoolean("lockOrientation", false),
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
            .putBoolean("lockOrientation", p.lockOrientation)
            .putFloat("brightness", p.brightness)
            .putBoolean("volumeKeysTurnPage", p.volumeKeysTurnPage)
            .apply()
    }
}
