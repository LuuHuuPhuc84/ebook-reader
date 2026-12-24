package com.example.ebookreader.data

import android.content.Context
import com.example.ebookreader.model.ReaderFont
import com.example.ebookreader.model.ReaderPrefs
import com.example.ebookreader.model.ReaderTheme
import com.example.ebookreader.model.ScrollMode

class ReaderPrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("reader_prefs", Context.MODE_PRIVATE)

    fun load(): ReaderPrefs {
        val legacyPaged = prefs.getBoolean("pagedMode", true)
        val defaultMode = if (legacyPaged) ScrollMode.PAGED_HORIZONTAL else ScrollMode.VERTICAL
        val mode = ScrollMode.fromId(prefs.getString("scrollMode", defaultMode.id))
        return ReaderPrefs(
            theme = ReaderTheme.fromId(prefs.getString("theme", ReaderTheme.SEPIA.id)),
            font = ReaderFont.fromId(prefs.getString("font", ReaderFont.SERIF.id)),
            fontSizeSp = prefs.getInt("fontSizeSp", 18).coerceIn(14, 32),
            lineHeight = prefs.getFloat("lineHeight", 1.15f).coerceIn(1.0f, 2.0f),
            marginDp = prefs.getInt("marginDp", 6).coerceIn(4, 32),
            justify = prefs.getBoolean("justify", true),
            pagedMode = mode == ScrollMode.PAGED_HORIZONTAL,
            scrollMode = mode,
            keepScreenOn = prefs.getBoolean("keepScreenOn", true),
            lockOrientation = prefs.getBoolean("lockOrientation", false),
            useFullScreenCutout = prefs.getBoolean("useFullScreenCutout", true),
            brightness = prefs.getFloat("brightness", -1f),
            volumeKeysTurnPage = prefs.getBoolean("volumeKeysTurnPage", true),
            ttsSpeed = prefs.getFloat("ttsSpeed", 1.0f).coerceIn(0.6f, 2.5f),
            ttsLanguage = prefs.getString("ttsLanguage", "vi-VN") ?: "vi-VN",
            ttsVoiceName = prefs.getString("ttsVoiceName", "") ?: "",
            stopTtsOnSwipe = prefs.getBoolean("stopTtsOnSwipe", true)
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
            .putBoolean("pagedMode", p.scrollMode == ScrollMode.PAGED_HORIZONTAL)
            .putString("scrollMode", p.scrollMode.id)
            .putBoolean("keepScreenOn", p.keepScreenOn)
            .putBoolean("lockOrientation", p.lockOrientation)
            .putBoolean("useFullScreenCutout", p.useFullScreenCutout)
            .putFloat("brightness", p.brightness)
            .putBoolean("volumeKeysTurnPage", p.volumeKeysTurnPage)
            .putFloat("ttsSpeed", p.ttsSpeed)
            .putString("ttsLanguage", p.ttsLanguage)
            .putString("ttsVoiceName", p.ttsVoiceName)
            .putBoolean("stopTtsOnSwipe", p.stopTtsOnSwipe)
            .apply()
    }
}
