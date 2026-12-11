package com.android.launcher9

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import com.syu.ipc.IModuleCallback
import com.syu.ipc.IRemoteModule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Клиент радио-модуля FYT (bindService action com.syu.ms.radio, индекс 1).
 * AIDL: com.syu.ipc.IRemoteModule / IModuleCallback (см. ANALYSIS.md §4.7.2).
 */
class RadioController(private val context: Context) {

    companion object {
        private const val TAG = "RadioController"
        private const val SERVICE_PACKAGE = "com.syu.ms"
        private const val SERVICE_ACTION = "com.syu.ms.radio"

        // cmd codes (services.jar -> p055s0/BinderC2613i)
        private const val CMD_NEXT_CHANNEL = 0
        private const val CMD_PREV_CHANNEL = 1
        private const val CMD_POWER_ON = 25

        // callback codes: 0 — текущая частота (10 кГц), 1 — диапазон/состояние
        private const val CALLBACK_FREQUENCY = 0
        private const val CALLBACK_BAND = 1
    }

    data class State(
        val frequency: Int? = null,
        val band: Int? = null,
        val powerOn: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var module: IRemoteModule? = null
    private var bound = false

    private val callback = object : IModuleCallback.Stub() {
        override fun onChange(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            val value = ints?.firstOrNull() ?: return
            when (code) {
                CALLBACK_FREQUENCY -> {
                    _state.value = _state.value.copy(frequency = value)
                }
                CALLBACK_BAND -> {
                    _state.value = _state.value.copy(band = value)
                }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            module = IRemoteModule.Stub.asInterface(service)
            bound = true
            Log.i(TAG, "radio module connected")
            runCatching {
                module?.register(callback, CALLBACK_FREQUENCY, 0)
                module?.register(callback, CALLBACK_BAND, 0)
            }.onFailure { Log.w(TAG, "register failed", it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            module = null
            bound = false
            Log.w(TAG, "radio module disconnected")
        }
    }

    fun start() {
        if (bound) return
        val intent = Intent(SERVICE_ACTION).setPackage(SERVICE_PACKAGE)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            Log.i(TAG, "bindService -> $SERVICE_PACKAGE/$SERVICE_ACTION, bound=$bound")
        } catch (t: Throwable) {
            Log.w(TAG, "bindService failed", t)
        }
    }

    fun stop() {
        if (!bound) return
        runCatching { module?.unregister(callback, CALLBACK_FREQUENCY) }
        runCatching { module?.unregister(callback, CALLBACK_BAND) }
        runCatching { context.unbindService(connection) }
        module = null
        bound = false
    }

    fun next() = command(CMD_NEXT_CHANNEL)

    fun prev() = command(CMD_PREV_CHANNEL)

    fun togglePower() {
        val next = !_state.value.powerOn
        command(CMD_POWER_ON, intArrayOf(if (next) 1 else 0))
        _state.value = _state.value.copy(powerOn = next)
    }

    fun formatFrequency(raw: Int?): String {
        if (raw == null || raw <= 0 || raw == 0x10000) return "—"
        return String.format(Locale.US, "%.2f", raw / 100.0)
    }

    fun formatBand(band: Int?): String = when (band) {
        0 -> "FM"
        1 -> "AM"
        else -> "FM"
    }

    private fun command(code: Int, ints: IntArray? = null) {
        val active = module ?: return
        runCatching { active.cmd(code, ints, null, null) }
            .onFailure { Log.w(TAG, "cmd $code failed", it) }
    }
}
