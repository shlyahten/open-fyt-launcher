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
import java.util.Locale

/**
 * Клиент радио-модуля FYT (bindService action com.syu.ms.radio, индекс 1).
 * Полная карта кодов — CONTRACTS_EXTENDED.md §1 (внимание: cb 0 = band, cb 1 = частота).
 *
 * Устойчивость при холодном старте и выходе из сна:
 *  - bindService повторяется с экспоненциальной задержкой (1с → 3с → 5с → … → 30с);
 *  - IBinder.getDeathRecipient ловит binderDied и инициирует реконнект;
 *  - после onServiceDisconnected колбэки IRemoteModule.register(...) регистрируются
 *    повторно в onServiceConnected.
 */
class RadioController(private val context: Context) {

    companion object {
        private const val TAG = "RadioController"
        private const val INITIAL_RECONNECT_DELAY_MS = 1_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        /** bindService вернул true, но onServiceConnected не пришёл — перепривязываемся. */
        private const val CONNECT_TIMEOUT_MS = 5_000L
    }

    data class State(
        val band: Int? = null,
        val frequency: Int? = null,
        val area: Int? = null,
        val stationId: Int? = null,
        val pty: Int? = null,
        val rdsText: String = "",
        val psName: String = "",
        val rdsEnabled: Boolean = false,
        val stereo: Boolean = false,
        val loc: Boolean = false,
        val scanning: Boolean = false,
        val searching: Boolean = false,
        val muted: Boolean = false,
        val powerOn: Boolean = false,
        /** stationId -> частота (FM ×10 кГц, AM кГц). */
        val presetFrequencies: Map<Int, Int> = emptyMap(),
        /** stationId -> имя пресета. */
        val presetNames: Map<Int, String> = emptyMap()
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var module: IRemoteModule? = null
    private var bound = false
    /** Текущая задержка реконнекта (мс). */
    private var reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
    private var connectJob: Job? = null

    private val callback = object : IModuleCallback.Stub() {
        /** Системный callback шины FYT: имя метода update зафиксировано в framework.jar (tx=1). */
        override fun update(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
            System.err.println("L9 RADIO CB code=" + code + " ints=" + ints?.joinToString() +
                " strs=" + strs?.joinToString())
            val s = _state.value
            val first = ints?.firstOrNull()
            val text = strs?.firstOrNull().orEmpty()
            _state.value = when (code) {
                FytRadio.Cb.BAND -> s.copy(band = first)
                FytRadio.Cb.FREQUENCY -> s.copy(frequency = first)
                FytRadio.Cb.AREA -> s.copy(area = first)
                FytRadio.Cb.STATION_ID -> s.copy(stationId = first)
                FytRadio.Cb.PTY -> s.copy(pty = first)
                FytRadio.Cb.RDS_TEXT -> s.copy(rdsText = text)
                FytRadio.Cb.PS_NAME -> s.copy(psName = text)
                FytRadio.Cb.RDS_ENABLE -> s.copy(rdsEnabled = (first ?: 0) != 0)
                FytRadio.Cb.STEREO -> s.copy(stereo = (first ?: 0) == 1)
                FytRadio.Cb.LOC -> s.copy(loc = (first ?: 0) != 0)
                FytRadio.Cb.SCAN_ACTIVE -> s.copy(scanning = (first ?: 0) != 0)
                FytRadio.Cb.SEARCH_ACTIVE -> s.copy(searching = (first ?: 0) != 0)
                FytRadio.Cb.STREAM_MUTE -> s.copy(muted = (first ?: 0) != 0)
                FytRadio.Cb.PRESET_FREQUENCY -> {
                    val stationId = ints?.getOrNull(0)
                    val freq = ints?.getOrNull(1)
                    if (stationId != null && freq != null) {
                        s.copy(presetFrequencies = s.presetFrequencies + (stationId to freq))
                    } else s
                }
                FytRadio.Cb.PRESET_NAME -> {
                    val stationId = ints?.firstOrNull()
                    if (stationId != null && text.isNotBlank()) {
                        s.copy(presetNames = s.presetNames + (stationId to text))
                    } else s
                }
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
            Log.i(TAG, "radio module connected")
            listOf(
                FytRadio.Cb.BAND, FytRadio.Cb.FREQUENCY, FytRadio.Cb.AREA,
                FytRadio.Cb.STATION_ID, FytRadio.Cb.PTY, FytRadio.Cb.RDS_TEXT,
                FytRadio.Cb.PRESET_FREQUENCY, FytRadio.Cb.PRESET_NAME,
                FytRadio.Cb.RDS_ENABLE, FytRadio.Cb.STEREO, FytRadio.Cb.LOC,
                FytRadio.Cb.SCAN_ACTIVE, FytRadio.Cb.SEARCH_ACTIVE,
                FytRadio.Cb.STREAM_MUTE, FytRadio.Cb.PS_NAME
            ).forEach { code ->
                runCatching { module?.register(callback, code, 1) }
                    .onFailure { Log.w(TAG, "register $code failed", it) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "radio module disconnected — scheduling reconnect")
            connectJob?.cancel()
            module = null
            bound = false
            scheduleReconnect()
        }
    }

    /** Запланировать реконнект с экспоненциальной задержкой. */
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
        val intent = Intent(FytRadio.ACTION).setPackage(FytBus.PKG)
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            Log.i(TAG, "bindService -> bound=$bound")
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

    fun shutdown() {
        // Синглтон ServiceLocator: не отменяем scope, иначе после пересоздания
        // Activity реконнект перестанет работать. Достаточно снять binding.
        stop()
    }

    fun next() = command(FytRadio.Cmd.NEXT_CHANNEL)
    fun prev() = command(FytRadio.Cmd.PREV_CHANNEL)
    fun seekUp() = command(FytRadio.Cmd.SEEK_UP)
    fun seekDown() = command(FytRadio.Cmd.SEEK_DOWN)
    fun freqUp() = command(FytRadio.Cmd.FREQ_UP)
    fun freqDown() = command(FytRadio.Cmd.FREQ_DOWN)
    fun scan() = command(FytRadio.Cmd.SCAN)

    fun selectChannel(stationId: Int) =
        command(FytRadio.Cmd.SELECT_CHANNEL, intArrayOf(stationId))

    fun setBand(band: Int) = command(FytRadio.Cmd.BAND, intArrayOf(band))

    fun setFrequency(band: Int, frequency: Int) =
        command(FytRadio.Cmd.FREQ, intArrayOf(band, frequency))

    fun setPower(on: Boolean) {
        command(FytRadio.Cmd.POWER_ON, intArrayOf(if (on) 1 else 0))
        _state.value = _state.value.copy(powerOn = on)
    }

    /** Локальная синхронизация состояния с MAIN APP_ID (обратного колбэка power нет). */
    fun markPower(on: Boolean) {
        if (_state.value.powerOn != on) _state.value = _state.value.copy(powerOn = on)
    }

    fun togglePower() = setPower(!_state.value.powerOn)

    fun setMute(muted: Boolean) =
        command(FytRadio.Cmd.SET_MUTE, intArrayOf(if (muted) 1 else 0))

    /** FM: ×10 кГц (8750..10800 -> 87.50..108.00); AM: кГц как есть. */
    fun formatFrequency(band: Int?, raw: Int?): String {
        if (raw == null || raw <= 0 || raw == 0x10000) return "—"
        return if ((band ?: FytRadio.Band.FM1) >= 65536) {
            String.format(Locale.US, "%.2f", raw / 100.0)
        } else {
            raw.toString()
        }
    }

    /** Короткое обозначение диапазона для карточки. */
    fun formatBand(band: Int?): String = when (band) {
        FytRadio.Band.AM1 -> "AM1"
        FytRadio.Band.AM2 -> "AM2"
        FytRadio.Band.FM2 -> "FM2"
        FytRadio.Band.FM3 -> "FM3"
        else -> "FM1"
    }

    private fun command(code: Int, ints: IntArray? = null) {
        val active = module ?: run {
            Log.w(TAG, "cmd $code skipped: module not bound")
            return
        }
        runCatching { active.cmd(code, ints, null, null) }
            .onFailure { Log.w(TAG, "cmd $code failed", it) }
    }
}
