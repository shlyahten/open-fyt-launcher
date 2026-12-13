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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Клиент BT-модуля FYT (bindService action com.syu.ms.bt, индекс 2) —
 * карточка rl_btav. Коды из CONTRACTS_EXTENDED.md §2.
 * Транспорт 0..5 помечен [I]: play/pause/next/prev/stop/play/pause —
 * подтвердить на живом BT (logcat «BT CMD = ...»).
 *
 * Устойчивость при холодном старте и выходе из сне:
 *  - bindService повторяется с экспоненциальной задержкой (1с → 3с → 5с → … → 30с);
 *  - IBinder.getDeathRecipient ловит binderDied и инициирует реконнект;
 *  - после onServiceDisconnected колбэки IRemoteModule.register(...) регистрируются
 *    повторно в onServiceConnected.
 */
class BtController(private val context: Context) {

    companion object {
        private const val TAG = "BtController"
        private const val INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        /** bindService вернул true, но onServiceConnected не пришёл — перепривязываемся. */
        private const val CONNECT_TIMEOUT_MS = 5_000L
    }

    data class State(
        val deviceName: String = "",
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val playing: Boolean = false,
        val a2dpState: Int = -1,
        val durationSec: Int = 0,
        val remainMs: Int = 0,
        val positionSec: Int = 0
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var module: IRemoteModule? = null
    private var bound = false
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null

    private val callback = object : IModuleCallback.Stub() {
        /** Системный callback шины FYT: имя метода update зафиксировано в framework.jar (tx=1). */
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            System.err.println("L9 BT CB code=$code ints=" + ints?.joinToString() +
                " floats=" + floats?.joinToString() + " strs=" + strs?.joinToString())
            val s = _state.value
            val text = strs?.firstOrNull().orEmpty()
            val num = ints?.firstOrNull()
            _state.value = when (code) {
                FytBt.Cb.DEVICE_NAME -> s.copy(deviceName = text)
                FytBt.Cb.TITLE -> s.copy(title = text)
                FytBt.Cb.ARTIST -> s.copy(artist = text)
                FytBt.Cb.ALBUM -> s.copy(album = text)
                FytBt.Cb.PLAY_STATE -> s.copy(playing = (num ?: 0) != 0)
                FytBt.Cb.A2DP_STATE -> s.copy(a2dpState = num ?: -1)
                FytBt.Cb.DURATION_SEC -> s.copy(durationSec = num ?: 0)
                FytBt.Cb.REMAIN_MS -> s.copy(remainMs = num ?: 0)
                FytBt.Cb.POSITION -> s.copy(positionSec = num ?: 0)
                else -> s
            }
        }
    }

    private val deathRecipient = object : android.os.IBinder.DeathRecipient {
        override fun binderDied() {
            Log.w(TAG, "binder died — scheduling reconnect")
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
            Log.i(TAG, "bt module connected")
            listOf(
                FytBt.Cb.DEVICE_NAME, FytBt.Cb.TITLE, FytBt.Cb.ARTIST,
                FytBt.Cb.ALBUM, FytBt.Cb.PLAY_STATE, FytBt.Cb.A2DP_STATE,
                FytBt.Cb.DURATION_SEC, FytBt.Cb.REMAIN_MS, FytBt.Cb.POSITION,
                FytBt.Cb.PHONE_STATE
            ).forEach { code ->
                runCatching { module?.register(callback, code, 1) }
                    .onFailure { Log.w(TAG, "register $code failed", it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "bt module disconnected — scheduling reconnect")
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
                Log.i(TAG, "reconnect attempt (delay was ${reconnectDelayMs} ms)")
                start()
            }
        }
    }

    fun start() {
        scope.coroutineContext.cancelChildren()
        if (bound) return
        val intent = Intent(FytBt.ACTION).setPackage(FytBus.PKG)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                scheduleReconnect()
            } else {
                // bindService вернул true — это лишь «запрос принят». Если колбэк
                // не придёт за CONNECT_TIMEOUT_MS, снимаем binding и пробуем снова.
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

    fun shutdown() {
        // Синглтон ServiceLocator: не отменяем scope, иначе после пересоздания
        // Activity реконнект перестанет работать. Достаточно снять binding.
        stop()
    }

    fun playPause() = command(FytBt.Cmd.PLAY_PAUSE)
    fun next() = command(FytBt.Cmd.NEXT)
    fun prev() = command(FytBt.Cmd.PREV)
    fun stopPlayback() = command(FytBt.Cmd.STOP)
    fun play() = command(FytBt.Cmd.PLAY)
    fun pause() = command(FytBt.Cmd.PAUSE)

    private fun command(code: Int) {
        System.err.println("BT CMD = " + code)
        val active = module ?: run {
            Log.w(TAG, "cmd $code skipped: module not bound")
            return
        }
        runCatching { active.cmd(code, null, null, null) }
            .onFailure { Log.w(TAG, "cmd $code failed", it) }
    }
}
