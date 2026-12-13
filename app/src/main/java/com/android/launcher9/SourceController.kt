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
 * MAIN-модуль FYT `com.syu.ms.main` (index 0): активный источник (APP_ID).
 * cmd 0 [appId] переключает источник (радио/BT/медиа), cb 0 отдаёт текущий appId.
 * Источник: decompiled_com.syu.ms (C2575a, C2578d).
 */
class SourceController(private val context: Context) {

    companion object {
        private const val TAG = "SourceController"
        private const val INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 5_000L
    }

    data class State(val appId: Int = -1)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var module: IRemoteModule? = null
    private var bound = false
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null

    private val callback = object : IModuleCallback.Stub() {
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            if (code != FytMain.CB_APP_ID) return
            val appId = ints?.firstOrNull() ?: return
            System.err.println("L9 MAIN CB appId=$appId")
            _state.value = State(appId)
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
            Log.i(TAG, "main module connected")
            runCatching { module?.register(callback, FytMain.CB_APP_ID, 1) }
                .onFailure { Log.w(TAG, "register appId failed", it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "main module disconnected — reconnect")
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
        val intent = Intent(FytMain.ACTION).setPackage(FytBus.PKG)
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

    fun appId(): Int = _state.value.appId

    fun setAppId(appId: Int) {
        val active = module ?: run {
            Log.w(TAG, "setAppId($appId) skipped: module not bound")
            return
        }
        runCatching { active.cmd(FytMain.CMD_APP_ID, intArrayOf(appId), null, null) }
            .onFailure { Log.w(TAG, "setAppId($appId) failed", it) }
    }
}
