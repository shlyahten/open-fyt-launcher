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
    private val lock = Any()

    @Volatile
    private var module: IRemoteModule? = null
    private var active = false
    private var bound = false
    private var bindingInFlight = false
    private var linkedBinder: IBinder? = null
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null

    private val callback: IModuleCallback.Stub = object : IModuleCallback.Stub() {
        /** Системный callback шины FYT: имя метода update зафиксировано в framework.jar (tx=1). */
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            onUpdate(code, ints, floats, strs)
        }
    }

    private val deathRecipient: IBinder.DeathRecipient = object : IBinder.DeathRecipient {
        override fun binderDied() {
            Log.w(tag, "binder died — scheduling reconnect")
            val prevBinder: IBinder?
            synchronized(lock) {
                connectJob?.cancel()
                connectJob = null
                prevBinder = linkedBinder
                linkedBinder = null
                module = null
                bound = false
                if (active) scheduleReconnectLocked()
            }
            if (prevBinder != null) {
                runCatching { prevBinder.unlinkToDeath(this, 0) }
            }
        }
    }

    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val remote = IRemoteModule.Stub.asInterface(service)
            val prevBinder: IBinder?
            val shouldRegister: Boolean
            synchronized(lock) {
                connectJob?.cancel()
                connectJob = null
                reconnectJob?.cancel()
                reconnectJob = null
                prevBinder = linkedBinder
                if (!active) {
                    linkedBinder = null
                    module = null
                    bound = false
                    shouldRegister = false
                } else {
                    linkedBinder = service
                    module = remote
                    bound = true
                    reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
                    shouldRegister = true
                }
            }
            if (prevBinder != null && prevBinder !== service) {
                runCatching { prevBinder.unlinkToDeath(deathRecipient, 0) }
            }
            if (!shouldRegister) {
                runCatching { context.unbindService(connection) }
                return
            }
            if (service != null) {
                val linked = runCatching {
                    service.linkToDeath(deathRecipient, 0)
                    true
                }.getOrDefault(false)
                if (!linked) {
                    Log.w(tag, "linkToDeath failed — treating binder as dead")
                    var unbindOnDead = false
                    synchronized(lock) {
                        connectJob?.cancel()
                        connectJob = null
                        if (linkedBinder === service) linkedBinder = null
                        module = null
                        unbindOnDead = bound
                        bound = false
                        if (active) scheduleReconnectLocked()
                    }
                    if (unbindOnDead) {
                        runCatching { context.unbindService(connection) }
                    }
                    return
                }
                if (!synchronized(lock) { active }) {
                    runCatching { service.unlinkToDeath(deathRecipient, 0) }
                    synchronized(lock) {
                        if (linkedBinder === service) linkedBinder = null
                    }
                    return
                }
            }
            Log.i(tag, "module connected ($action)")
            callbackCodes.forEach { code ->
                runCatching { remote?.register(callback, code, 1) }
                    .onFailure { Log.w(tag, "register $code failed", it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(tag, "module disconnected — scheduling reconnect")
            val prevBinder: IBinder?
            synchronized(lock) {
                connectJob?.cancel()
                connectJob = null
                prevBinder = linkedBinder
                linkedBinder = null
                module = null
                bound = false
                if (active) scheduleReconnectLocked()
            }
            if (prevBinder != null) {
                runCatching { prevBinder.unlinkToDeath(deathRecipient, 0) }
            }
        }
    }

    private fun scheduleReconnectLocked(): Unit {
        if (!active || bound || bindingInFlight || module != null) return
        reconnectJob?.cancel()
        val delayMs = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 3).coerceAtMost(MAX_RECONNECT_DELAY_MS)
        reconnectJob = scope.launch {
            delay(delayMs)
            val shouldStart = synchronized(lock) {
                reconnectJob = null
                active && !bound && !bindingInFlight && module == null
            }
            if (shouldStart) {
                Log.i(tag, "reconnect attempt (delay=$delayMs ms)")
                start()
            }
        }
    }

    fun start(): Unit {
        synchronized(lock) {
            active = true
            if (bound || bindingInFlight || module != null) return
            reconnectJob?.cancel()
            reconnectJob = null
            connectJob?.cancel()
            connectJob = null
            bindingInFlight = true
        }
        val intent = Intent(action).setPackage(FytBus.PKG)
        var bindOk = false
        try {
            bindOk = try {
                context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            } catch (t: Throwable) {
                Log.w(tag, "bindService failed", t)
                false
            }
        } finally {
            var unbindNeeded = false
            synchronized(lock) {
                bindingInFlight = false
                if (!active) {
                    unbindNeeded = bindOk
                    bound = false
                } else {
                    bound = bindOk
                    if (!bindOk) {
                        scheduleReconnectLocked()
                    } else if (module == null) {
                        connectJob?.cancel()
                        connectJob = scope.launch {
                            delay(CONNECT_TIMEOUT_MS)
                            var timeoutUnbind = false
                            synchronized(lock) {
                                if (active && module == null) {
                                    Log.w(tag, "connect timeout — rebinding")
                                    timeoutUnbind = bound
                                    bound = false
                                    connectJob = null
                                    scheduleReconnectLocked()
                                }
                            }
                            if (timeoutUnbind) {
                                runCatching { context.unbindService(connection) }
                            }
                        }
                    }
                }
            }
            if (unbindNeeded) {
                runCatching { context.unbindService(connection) }
            }
        }
    }

    fun stop(): Unit {
        val prevBinder: IBinder?
        val wasBound: Boolean
        synchronized(lock) {
            active = false
            connectJob?.cancel()
            connectJob = null
            reconnectJob?.cancel()
            reconnectJob = null
            prevBinder = linkedBinder
            linkedBinder = null
            wasBound = bound
            bound = false
            module = null
        }
        if (prevBinder != null) {
            runCatching { prevBinder.unlinkToDeath(deathRecipient, 0) }
        }
        if (wasBound) {
            runCatching { context.unbindService(connection) }
        }
    }

    fun command(
        code: Int,
        ints: IntArray? = null,
        floats: FloatArray? = null,
        strs: Array<String>? = null,
    ) {
        val activeModule = module ?: run {
            Log.w(tag, "cmd $code skipped: module not bound")
            return
        }
        if (Log.isLoggable(tag, Log.DEBUG)) {
            Log.d(tag, "cmd $code ints=${ints?.joinToString() ?: "null"}")
        }
        runCatching { activeModule.cmd(code, ints, floats, strs) }
            .onFailure { Log.w(tag, "cmd $code failed", it) }
    }
}
