package com.example.ebookreader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * Lightweight Foreground Service keeping TTS alive when the screen is off
 * or the user switches apps, with Previous / Next / Stop controls.
 */
class TtsService : Service() {

    companion object {
        const val CHANNEL_ID = "ebook_tts_channel"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.example.ebookreader.TTS_START"
        const val ACTION_STOP = "com.example.ebookreader.TTS_STOP"
        const val ACTION_PREV = "com.example.ebookreader.TTS_PREV"
        const val ACTION_NEXT = "com.example.ebookreader.TTS_NEXT"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_BOOK_ID = "extra_book_id"
        var onStopRequested: (() -> Unit)? = null
        var onPrevChapterRequested: (() -> Unit)? = null
        var onNextChapterRequested: (() -> Unit)? = null
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                onStopRequested?.invoke()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                onPrevChapterRequested?.invoke()
            }
            ACTION_NEXT -> {
                onNextChapterRequested?.invoke()
            }
            ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
                acquireWakeLock()
                startForeground(NOTIFICATION_ID, buildNotification(title, bookId))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tts_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm?.createNotificationChannel(ch)
        }
    }

    private fun serviceAction(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, TtsService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(title: String, bookId: String?): Notification {
        val openIntent = Intent(this, ReaderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!bookId.isNullOrBlank()) putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(getString(R.string.tts_notif_title, title))
            .setContentText(getString(R.string.tts_notif_text))
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_previous, getString(R.string.tts_notif_prev), serviceAction(ACTION_PREV, 2))
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.tts_notif_stop), serviceAction(ACTION_STOP, 1))
            .addAction(android.R.drawable.ic_media_next, getString(R.string.tts_notif_next), serviceAction(ACTION_NEXT, 3))
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eBooxLite::TtsWakeLock").apply {
            acquire(2 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }
}
