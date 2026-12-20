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
import kotlinx.coroutines.launch

/**
 * Общий клиент AIDL-шины FYT (`com.syu.ms`): подключение с таймаутом,
 * экспоненциальный реконнект, `DeathRecipient`, повторная регистрация
 * колбэков (`IModuleCallback.update`) и безопасная отправка `cmd(...)`.
 */
class FytModuleClient(
    private val context: Context,
    private val action: String,
    private val tag: String,
    private val callbackCodes: List<Int>,
    private val onUpdate: (code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) -> Unit,
) {
    companion object {
        private const val INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 5_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var module: IRemoteModule? = null
    private var bound = false
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null

    private val callback = object : IModuleCallback.Stub() {
        /** Системный callback шины FYT: имя метода update зафиксировано в framework.jar (tx=1). */
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            onUpdate(code, ints, floats, strs)
        }
    }

    private val deathRecipient = IBinder.DeathRecipient {
        Log.w(tag, "binder died — scheduling reconnect")
        connectJob?.cancel()
        module = null
        bound = false
        scheduleReconnect()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            connectJob?.cancel()
            runCatching { service?.linkToDeath(deathRecipient, 0) }
            module = IRemoteModule.Stub.asInterface(service)
            bound = true
            reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
            Log.i(tag, "module connected ($action)")
            callbackCodes.forEach { code ->
                runCatching { module?.register(callback, code, 1) }
                    .onFailure { Log.w(tag, "register $code failed", it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(tag, "module disconnected — scheduling reconnect")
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
            if (!bound) {
                Log.i(tag, "reconnect attempt (delay=$reconnectDelayMs ms)")
                start()
            }
        }
    }

    fun start() {
        scope.coroutineContext.cancelChildren()
        if (bound) return
        val intent = Intent(action).setPackage(FytBus.PKG)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                scheduleReconnect()
            } else {
                connectJob = scope.launch {
                    delay(CONNECT_TIMEOUT_MS)
                    if (module == null) {
                        Log.w(tag, "connect timeout — rebinding")
                        runCatching { context.unbindService(connection) }
                        bound = false
                        scheduleReconnect()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "bindService failed", t)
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

    fun command(
        code: Int,
        ints: IntArray? = null,
        floats: FloatArray? = null,
        strs: Array<String>? = null,
    ) {
        val active = module ?: run {
            Log.w(tag, "cmd $code skipped: module not bound")
            return
        }
        Log.d(tag, "cmd $code ints=${ints?.joinToString() ?: "null"}")
        runCatching { active.cmd(code, ints, floats, strs) }
            .onFailure { Log.w(tag, "cmd $code failed", it) }
    }
}
