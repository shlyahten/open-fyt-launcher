package com.android.launcher9

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Контроллер онлайн-радио (`com.syu.onlineradio`).
 * Принимает broadcasts `com.syu.onlineradio.data` и `.message`,
 * отправляет команды `next` / `playpause` / `prev` (CONTRACTS_EXTENDED.md §4–5).
 */
class OnlineRadioController(private val context: Context) {

    companion object {
        private const val TAG = "OnlineRadioController"
    }

    data class State(
        val title: String = "",
        val author: String = "",
        val cover: String? = null,
        val message: String = "",
        val playing: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun handleBroadcast(intent: Intent) {
        val action = intent.action ?: return
        val extras = intent.extras
        if (extras != null && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "$action extras=${extras.keySet().joinToString()}")
        }
        when (action) {
            FytOnlineRadio.ACTION_DATA -> {
                var prevTitle = ""
                var prevCover: String? = null
                var nextState: State? = null
                _state.update { cur ->
                    prevTitle = cur.title
                    prevCover = cur.cover
                    val title = firstString(extras, FytOnlineRadio.EXTRA_TITLE, "song", "station", "name")
                        ?: cur.title
                    val author = firstString(extras, FytOnlineRadio.EXTRA_AUTHOR, "artist", "radio")
                        ?: cur.author
                    val cover = firstString(extras, FytOnlineRadio.EXTRA_COVER, "logo", "pic", "img", "url")
                        ?: cur.cover
                    val playing = extractPlaying(extras, cur.playing)
                    val updated = cur.copy(
                        title = title,
                        author = author,
                        cover = cover,
                        playing = playing,
                    )
                    if (updated == cur) {
                        nextState = null
                        cur
                    } else {
                        nextState = updated
                        updated
                    }
                }
                val changed = nextState
                if (changed != null &&
                    (changed.title != prevTitle || changed.cover != prevCover) &&
                    Log.isLoggable(TAG, Log.DEBUG)
                ) {
                    Log.d(TAG, "data name=${changed.title} logo=${changed.cover} playing=${changed.playing}")
                }
            }
            FytOnlineRadio.ACTION_MESSAGE -> {
                val msg = firstString(extras, FytOnlineRadio.EXTRA_MESSAGE, "msg", "text").orEmpty()
                _state.update { cur ->
                    val updated = cur.copy(
                        message = msg,
                        playing = inferOnlineRadioPlaying(msg, cur.playing),
                    )
                    if (updated == cur) cur else updated
                }
            }
        }
    }

    fun isServiceAlive(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return runCatching {
            am.runningAppProcesses?.any {
                it.processName == FytOnlineRadio.PKG || it.pkgList?.contains(FytOnlineRadio.PKG) == true
            } == true
        }.getOrDefault(false)
    }

    fun playPause(): Boolean = sendAction(FytOnlineRadio.ACTION_PLAY_PAUSE)
    fun next(): Boolean = sendAction(FytOnlineRadio.ACTION_NEXT)
    fun prev(): Boolean = sendAction(FytOnlineRadio.ACTION_PREV)

    /**
     * Отправляет broadcast управления, если процесс `com.syu.onlineradio` жив.
     * Возвращает false, если сервис был убит (например после FM) — тогда UI должен
     * открыть `com.syu.onlineradio` для поднятия `FmbdService`.
     */
    private fun sendAction(action: String): Boolean {
        if (!isServiceAlive()) return false
        val intent = Intent(action).setPackage(FytOnlineRadio.PKG)
        return runCatching {
            context.sendBroadcast(intent)
            true
        }.onFailure {
            Log.w(TAG, "sendBroadcast $action failed", it)
        }.getOrDefault(false)
    }

    private fun firstString(extras: Bundle?, vararg keys: String): String? {
        extras ?: return null
        for (key in keys) {
            val v = extras.getString(key)?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    private fun extractPlaying(extras: Bundle?, fallback: Boolean): Boolean {
        extras ?: return fallback
        return readPlayFlag(extras, FytOnlineRadio.EXTRA_IS_PLAY)
            ?: readPlayFlag(extras, "status")
            ?: fallback
    }

    @Suppress("DEPRECATION")
    private fun readPlayFlag(extras: Bundle, key: String): Boolean? {
        if (!extras.containsKey(key)) return null
        return when (val raw = extras.get(key)) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("play", true) || raw == "1" || raw.equals("true", true)
            else -> null
        }
    }
}

internal fun inferOnlineRadioPlaying(message: String, current: Boolean): Boolean {
    val m = message.trim()
    if (m.isEmpty()) return current
    return when {
        m.equals("PlayStart", ignoreCase = true) ||
            m.equals("Playing", ignoreCase = true) ||
            m.equals("Start", ignoreCase = true) -> true
        m.equals("PlayEnd", ignoreCase = true) ||
            m.equals("PlayPause", ignoreCase = true) ||
            m.equals("Pause", ignoreCase = true) ||
            m.equals("Stop", ignoreCase = true) ||
            m.equals("Error", ignoreCase = true) -> false
        else -> current
    }
}
