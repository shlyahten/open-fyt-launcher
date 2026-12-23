package com.android.launcher9

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Клиент BT-модуля FYT (`com.syu.ms.bt`, индекс 2) для карточки rl_btav. */
class BtController(context: Context) {

    companion object {
        private const val TAG = "BtController"
        private val REGISTER_CODES = listOf(
            FytBt.Cb.TITLE, FytBt.Cb.ARTIST, FytBt.Cb.DURATION_MS,
            FytBt.Cb.REMOTE_ADDRESS, FytBt.Cb.DEVICE_NAME,
            FytBt.Cb.ALBUM, FytBt.Cb.PLAY_STATE, FytBt.Cb.A2DP_STATE,
            FytBt.Cb.DURATION_SEC, FytBt.Cb.REMAIN_MS, FytBt.Cb.POSITION_MS,
            FytBt.Cb.PHONE_STATE,
        )
    }

    data class State(
        val deviceName: String = "",
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val playing: Boolean = false,
        val a2dpState: Int = -1,
        val durationMs: Int = 0,
        val durationSec: Int = 0,
        val remainMs: Int = 0,
        val positionMs: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val client = FytModuleClient(
        context = context,
        action = FytBt.ACTION,
        tag = TAG,
        callbackCodes = REGISTER_CODES,
    ) { code, ints, floats, strs ->
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(
                TAG,
                "callback code=$code ints=${ints?.joinToString()} " +
                    "floats=${floats?.joinToString()} strs=${strs?.joinToString()}"
            )
        }
        val text = strs?.firstOrNull().orEmpty().trim()
        val num = ints?.firstOrNull()
        _state.update { s ->
            when (code) {
                FytBt.Cb.TITLE -> s.copy(title = text)
                FytBt.Cb.ARTIST -> s.copy(artist = text)
                FytBt.Cb.ALBUM -> s.copy(album = text)
                FytBt.Cb.DEVICE_NAME -> s.copy(deviceName = text)
                FytBt.Cb.DURATION_MS -> s.copy(durationMs = num ?: 0)
                FytBt.Cb.PLAY_STATE -> s.copy(playing = (num ?: 0) != 0)
                FytBt.Cb.A2DP_STATE -> s.copy(a2dpState = num ?: -1)
                FytBt.Cb.DURATION_SEC -> s.copy(durationSec = num ?: 0)
                FytBt.Cb.REMAIN_MS -> s.copy(remainMs = num ?: 0)
                FytBt.Cb.POSITION_MS -> s.copy(positionMs = num ?: 0)
                else -> s
            }
        }
    }

    fun start() = client.start()
    fun stop() = client.stop()
    fun shutdown() = stop()

    fun playPause() = client.command(FytBt.Cmd.PLAY_PAUSE)
    fun next() = client.command(FytBt.Cmd.NEXT)
    fun prev() = client.command(FytBt.Cmd.PREV)
    fun stopPlayback() = client.command(FytBt.Cmd.STOP)
    fun play() = client.command(FytBt.Cmd.PLAY)
    fun pause() = client.command(FytBt.Cmd.PAUSE)
}
