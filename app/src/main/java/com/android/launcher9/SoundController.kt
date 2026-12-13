package com.android.launcher9

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.syu.ipc.IModuleCallback
import com.syu.ipc.IRemoteModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Аудио-модуль FYT `com.syu.ms.sound` (index 4).
 * Громкость и mute на этой прошивке — команды MCU, а не AudioManager:
 *  - cmd 0 [0..36] — абсолютная громкость, -1/-2 — шаг, -5 — mute;
 *  - cmd 7 [0/1/2] — mute off/on/toggle;
 *  - cb 2 — текущая громкость, cb 13 — mute.
 * Источник: decompiled_com.syu.ms (BinderC2645i, C2643g.m9780w0/m9755k).
 */
class SoundController(private val context: Context) {

    companion object {
        private const val TAG = "SoundController"
        private const val INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 5_000L
    }

    data class State(
        /** -1 — ещё не пришло от модуля. */
        val volume: Int = -1,
        val muted: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var module: IRemoteModule? = null
    private var bound = false
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null

    private val callback = object : IModuleCallback.Stub() {
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            val first = ints?.firstOrNull() ?: return
            System.err.println("L9 SOUND CB code=$code ints=" + ints.joinToString())
            val s = _state.value
            _state.value = when (code) {
                FytSound.Cb.VOLUME -> s.copy(volume = first.coerceIn(0, FytSound.MAX_VOLUME))
                FytSound.Cb.MUTE -> s.copy(muted = first != 0)
                else -> s
            }
        }
    }

    private val deathRecipient = object : android.os.IBinder.DeathRecipient {
        override fun binderDied() {
            Log.w(TAG, "binder died — reconnect")
            connectJob?.cancel()
            module = null
            bound = false
            scheduleReconnect()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            connectJob?.cancel()
            runCatching { service?.linkToDeath(deathRecipient, 0) }
            module = IRemoteModule.Stub.asInterface(service)
            bound = true
            reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
            Log.i(TAG, "sound module connected")
            listOf(FytSound.Cb.VOLUME, FytSound.Cb.MUTE).forEach { code ->
                runCatching { module?.register(callback, code, 1) }
                    .onFailure { Log.w(TAG, "register $code failed", it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "sound module disconnected — reconnect")
            connectJob?.cancel()
            module = null
            bound = false
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        scope.launch {
            delay(reconnectDelayMs)
            reconnectDelayMs = (reconnectDelayMs * 3).coerceAtMost(MAX_RECONNECT_DELAY_MS)
            if (!bound) start()
        }
    }

    fun start() {
        scope.coroutineContext.cancelChildren()
        if (bound) return
        val intent = Intent(FytSound.ACTION).setPackage(FytBus.PKG)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                scheduleReconnect()
            } else {
                connectJob = scope.launch {
                    delay(CONNECT_TIMEOUT_MS)
                    if (module == null) {
                        Log.w(TAG, "connect timeout — rebinding")
                        runCatching { context.unbindService(connection) }
                        bound = false
                        scheduleReconnect()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "bindService failed", t)
            scheduleReconnect()
        }
    }

    fun stop() {
        scope.coroutineContext.cancelChildren()
        connectJob = null
        if (!bound) return
        runCatching { context.unbindService(connection) }
        module = null
        bound = false
    }

    fun shutdown() = stop()

    fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, FytSound.MAX_VOLUME)
        command(FytSound.Cmd.VOLUME, intArrayOf(clamped))
        // Оптимистично: модуль может не присылать cb 2 при каждом изменении.
        _state.value = _state.value.copy(volume = clamped)
    }

    fun volumeUp() = command(FytSound.Cmd.VOLUME, intArrayOf(-1))
    fun volumeDown() = command(FytSound.Cmd.VOLUME, intArrayOf(-2))

    fun setMuted(muted: Boolean) {
        command(FytSound.Cmd.MUTE, intArrayOf(if (muted) 1 else 0))
        _state.value = _state.value.copy(muted = muted)
    }

    fun toggleMute() = setMuted(!_state.value.muted)

    private fun command(code: Int, ints: IntArray) {
        val active = module ?: run {
            Log.w(TAG, "cmd $code skipped: module not bound")
            return
        }
        runCatching { active.cmd(code, ints, null, null) }
            .onFailure { Log.w(TAG, "cmd $code failed", it) }
    }
}
