package com.android.launcher9

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Аудио-модуль FYT `com.syu.ms.sound` (index 4): громкость MCU `0..36` и mute.
 */
class SoundController(context: Context) {

    companion object {
        private const val TAG = "SoundController"
        private val REGISTER_CODES = listOf(FytSound.Cb.VOLUME, FytSound.Cb.MUTE)
    }

    data class State(
        /** -1 — ещё не пришло от модуля. */
        val volume: Int = -1,
        val muted: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val client = FytModuleClient(
        context = context,
        action = FytSound.ACTION,
        tag = TAG,
        callbackCodes = REGISTER_CODES,
    ) { code, ints, _, _ ->
        val first = ints?.firstOrNull() ?: return@FytModuleClient
        System.err.println("L9 SOUND CB code=$code ints=" + ints.joinToString())
        val s = _state.value
        _state.value = when (code) {
            FytSound.Cb.VOLUME -> s.copy(volume = first.coerceIn(0, FytSound.MAX_VOLUME))
            FytSound.Cb.MUTE -> s.copy(muted = first != 0)
            else -> s
        }
    }

    fun start() = client.start()
    fun stop() = client.stop()
    fun shutdown() = stop()

    fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, FytSound.MAX_VOLUME)
        client.command(FytSound.Cmd.VOLUME, intArrayOf(clamped))
        _state.value = _state.value.copy(volume = clamped)
    }

    fun volumeUp() = client.command(FytSound.Cmd.VOLUME, intArrayOf(-1))
    fun volumeDown() = client.command(FytSound.Cmd.VOLUME, intArrayOf(-2))

    fun setMuted(muted: Boolean) {
        val code = if (muted) FytSound.Cmd.MUTE_ON else FytSound.Cmd.MUTE_OFF
        client.command(FytSound.Cmd.VOLUME, intArrayOf(code))
        _state.value = _state.value.copy(muted = muted)
    }

    fun toggleMute() {
        client.command(FytSound.Cmd.VOLUME, intArrayOf(FytSound.Cmd.MUTE_TOGGLE))
        _state.value = _state.value.copy(muted = !_state.value.muted)
    }
}
