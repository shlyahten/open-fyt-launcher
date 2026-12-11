package com.android.launcher9

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * Приёмник медиа-метаданных из FYT-шины:
 * startService(Intent("com.fyt.launcher.music").setPackage("com.android.launcher9"))
 * extras: play_state/title/play_artist/play_album/play_cur/play_total/play_path/favorite_state
 * (см. ANALYSIS.md §4.7.1; источник — ru.fytmods.widgetupdater).
 */
class MusicReceiverService : Service() {

    companion object {
        private const val TAG = "MusicReceiverService"
        private const val ACTION_MUSIC = "com.fyt.launcher.music"
        private const val PLACEHOLDER = "\u2060"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            handleIntent(intent)
        }
        return START_NOT_STICKY
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action != ACTION_MUSIC) {
            Log.d(TAG, "ignored action ${intent.action}")
            return
        }
        val title = intent.getStringExtra("title").clean()
        val artist = intent.getStringExtra("play_artist").clean()
        val playing = intent.getBooleanExtra("play_state", false)
        val position = intent.getLongExtra("play_cur", 0L)
        val duration = intent.getLongExtra("play_total", 0L)
        val artPath = intent.getStringExtra("play_path")?.takeIf { it.isNotBlank() && it != "/$PLACEHOLDER" }

        MediaState.update(
            MediaState.Info(
                title = title,
                artist = artist,
                playing = playing,
                positionMs = position,
                durationMs = duration,
                albumArtPath = artPath
            )
        )
    }

    private fun String?.clean(): String = when (this) {
        null, PLACEHOLDER -> ""
        else -> this
    }
}
