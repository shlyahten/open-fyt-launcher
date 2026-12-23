package com.android.launcher9

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * Шина метаданных/статусов FYT: приёмник + ретрансляция в SystemUI (Этап 8).
 * Плееры (ru.fytmods.widgetupdater и др.) шлют сюда startService с extras:
 *   play_state/title/play_artist/play_album/play_cur/play_total/play_path/favorite_state
 * Все принятые actions один раз пробрасываем в com.android.systemui тем же
 * action/extras (как оригинальный MusicService лаунчера, тег hzq4):
 *   com.fyt.launcher.music, com.fyt.launcher.spotify.music,
 *   com.fyt.launcher.spotify.musicPkg, ...systemui.signal/weather/wifi/bt/bt.battery
 * Обратный контур невозможен: SystemUI не шлёт эти actions обратно в лаунчер.
 */
class MusicReceiverService : Service() {

    companion object {
        private const val TAG = "MusicReceiverService"
        private const val SYSTEMUI_PKG = "com.android.systemui"
        private const val PLACEHOLDER = "⁠"

        const val ACTION_MUSIC = "com.fyt.launcher.music"
        const val ACTION_SPOTIFY = "com.fyt.launcher.spotify.music"
        const val ACTION_SPOTIFY_PKG = "com.fyt.launcher.spotify.musicPkg"
        const val ACTION_SIGNAL = "com.fyt.launcher.systemui.signal"
        const val ACTION_WEATHER = "com.fyt.launcher.systemui.weather"
        const val ACTION_WIFI = "com.fyt.launcher.systemui.wifi"
        const val ACTION_BT = "com.fyt.launcher.systemui.bt"
        const val ACTION_BT_BATTERY = "com.fyt.launcher.systemui.bt.battery"

        /** Разрешённые к обработке и ретрансляции actions (защита от произвольного action). */
        private val ALLOWED_ACTIONS = setOf(
            ACTION_MUSIC, ACTION_SPOTIFY, ACTION_SPOTIFY_PKG,
            ACTION_SIGNAL, ACTION_WEATHER, ACTION_WIFI, ACTION_BT, ACTION_BT_BATTERY,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) handleIntent(intent)
        return START_NOT_STICKY
    }

    private fun handleIntent(intent: Intent) {
        // Whitelist: чужой action не должен ни менять состояние, ни уходить дальше
        // в SystemUI через relayToSystemUi().
        if (intent.action !in ALLOWED_ACTIONS) {
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "ignored action ${intent.action}")
            return
        }
        when (intent.action) {
            ACTION_MUSIC, ACTION_SPOTIFY -> handleMusic(intent)
            ACTION_SPOTIFY_PKG -> {
                val pkg = intent.getStringExtra("pkg")
                    ?: intent.getStringExtra("package")
                    ?: intent.getStringExtra("musicPkg")
                if (!pkg.isNullOrBlank()) {
                    MediaState.updateSourcePackage(pkg)
                }
            }
            ACTION_SIGNAL -> updateFrom(intent, "signal", "state") { v ->
                SystemUiState.update { it.copy(signal = v) }
            }
            ACTION_WEATHER -> { /* Погода на топ-баре отключена, но ретрансляция в SystemUI ниже сохраняется. */ }
            ACTION_WIFI -> updateFrom(intent, "wifi", "ssid", "state") { v ->
                SystemUiState.update { it.copy(wifi = v) }
            }
            ACTION_BT -> updateFrom(intent, "bt", "state", "name", "device") { v ->
                SystemUiState.update { it.copy(bt = v) }
            }
            ACTION_BT_BATTERY -> {
                val level = intent.getIntExtra("level", -1)
                    .takeIf { it >= 0 }
                    ?: intent.getIntExtra("battery", -1).takeIf { it >= 0 }
                    ?: intent.getStringExtra("level")?.toIntOrNull()
                if (level != null) {
                    SystemUiState.update { it.copy(btBattery = level.coerceIn(0, 100)) }
                }
            }
            else -> if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "ignored action ${intent.action}")
        }
        relayToSystemUi(intent)
    }

    private fun handleMusic(intent: Intent) {
        val nextTitle = intent.getStringExtra("title").clean()
        val nextArtist = intent.getStringExtra("play_artist").clean()
        val nextPlaying = intent.getBooleanExtra("play_state", false)
        val nextPositionMs = intent.getLongExtra("play_cur", 0L)
        val nextDurationMs = intent.getLongExtra("play_total", 0L)
        val path = intent.getStringExtra("play_path")
            ?.takeIf { it.isNotBlank() && it != "/$PLACEHOLDER" }
        val now = android.os.SystemClock.elapsedRealtime()
        MediaState.update { cur ->
            val sameTrack = nextTitle == cur.title
            // Шина шлёт апдейты каждые ~500 мс: сохраняем кэш NLS-обложки как fallback,
            // если play_path ещё не обновился или записан в ID3-контейнере.
            val candidate = cur.copy(
                title = nextTitle,
                artist = nextArtist,
                playing = nextPlaying,
                positionMs = nextPositionMs,
                durationMs = nextDurationMs,
                albumArtPath = path ?: if (sameTrack) cur.albumArtPath else null,
                albumArtKey = if (sameTrack) cur.albumArtKey else null,
                positionUpdatedElapsedMs = now,
                playbackSpeed = 1f,
            )
            val (reconciledPos, reconciledAt) = reconcilePlaybackPosition(cur, candidate, now)
            val keptCur = sameTrack &&
                reconciledPos == cur.positionMs &&
                reconciledAt == cur.positionUpdatedElapsedMs
            val updated = candidate.copy(
                positionMs = reconciledPos,
                positionUpdatedElapsedMs = reconciledAt,
                playbackSpeed = if (keptCur) cur.playbackSpeed else candidate.playbackSpeed,
            )
            if (updated == cur) cur else updated
        }
    }

    private fun updateFrom(intent: Intent, vararg keys: String, apply: (String) -> Unit) {
        val value = keys.firstNotNullOfOrNull { intent.getStringExtra(it) }
            ?.takeIf { it.isNotBlank() }
        if (value != null) apply(value)
    }

    /** Ретрансляция в SystemUI: один раз, без изменений extras. */
    private fun relayToSystemUi(intent: Intent) {
        val relay = Intent(intent.action).apply {
            setPackage(SYSTEMUI_PKG)
            intent.extras?.let { putExtras(it) }
        }
        try {
            sendBroadcast(relay)
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "relay -> $SYSTEMUI_PKG ${intent.action}")
        } catch (e: SecurityException) {
            // SystemUI-ресивер неэкспортирован или недоступен — не спамим logcat со stack trace.
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "relay blocked: ${intent.action}")
        } catch (t: Throwable) {
            Log.w(TAG, "relay failed", t)
        }
    }

    private fun String?.clean(): String = when (this) {
        null, PLACEHOLDER -> ""
        else -> this
    }
}
