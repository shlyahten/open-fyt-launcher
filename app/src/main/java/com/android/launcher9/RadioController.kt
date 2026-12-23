package com.android.launcher9

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Клиент радио-модуля FYT (`com.syu.ms.radio`, индекс 1) с кэшированием последней
 * настроенной станции в `SharedPreferences`.
 */
class RadioController(private val context: Context) {

    companion object {
        private const val TAG = "RadioController"
        private const val PREFS_NAME = "launcher9_radio"
        private const val RADIO_PKG = "com.syu.radio"
        private const val ACTION_RADIO_KEEP_ALIVE = "com.syu.radio.keepAlive"
        private const val KEY_BAND = "last_band"
        private const val KEY_FREQ = "last_freq"
        private const val KEY_PS = "last_ps"
        private const val KEY_RDS = "last_rds"
        private const val KEY_CATALOG_NAME = "last_catalog_name"
        private const val KEY_LOGO_PATH = "last_logo_path"

        private val REGISTER_CODES = listOf(
            FytRadio.Cb.BAND, FytRadio.Cb.FREQUENCY, FytRadio.Cb.AREA,
            FytRadio.Cb.STATION_ID, FytRadio.Cb.PTY, FytRadio.Cb.RDS_TEXT,
            FytRadio.Cb.PRESET_FREQUENCY, FytRadio.Cb.PRESET_NAME,
            FytRadio.Cb.RDS_ENABLE, FytRadio.Cb.STEREO, FytRadio.Cb.LOC,
            FytRadio.Cb.SCAN_ACTIVE, FytRadio.Cb.SEARCH_ACTIVE,
            FytRadio.Cb.STREAM_MUTE, FytRadio.Cb.PS_NAME,
        )

        /** FM: ×10 кГц (8750..10800 -> 87.50..108.00); AM: кГц как есть. */
        fun formatFrequency(band: Int?, raw: Int?): String {
            if (raw == null || raw <= 0 || raw == 0x10000) return "—"
            return if ((band ?: FytRadio.Band.FM1) >= 65536) {
                String.format(Locale.US, "%.2f", raw / 100.0)
            } else {
                raw.toString()
            }
        }

        /** Короткое обозначение диапазона для карточки радио. */
        fun formatBand(band: Int?): String = when (band) {
            FytRadio.Band.AM1 -> "AM1"
            FytRadio.Band.AM2 -> "AM2"
            FytRadio.Band.FM2 -> "FM2"
            FytRadio.Band.FM3 -> "FM3"
            else -> "FM1"
        }
    }

    data class State(
        val band: Int? = null,
        val frequency: Int? = null,
        val area: Int? = null,
        val stationId: Int? = null,
        val pty: Int? = null,
        val rdsText: String = "",
        val psName: String = "",
        val catalogName: String = "",
        val logoPath: String? = null,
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
        val presetNames: Map<Int, String> = emptyMap(),
    )

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val radioType: String by lazy { SystemProps.get(FytRadio.PROP_RADIO_TYPE, "") }
    private val _state = MutableStateFlow(restoreLastStation())
    val state: StateFlow<State> = _state
    private val keepAliveLock = Any()
    private var keepAliveBound = false

    private val keepAliveConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "com.syu.radio keepAlive connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "com.syu.radio keepAlive disconnected")
        }

        override fun onNullBinding(name: ComponentName?) {
            // MyService может возвращать null из onBind(), но привязка всё равно удерживает процесс.
            Log.d(TAG, "com.syu.radio keepAlive null binding (process kept alive)")
        }
    }

    private val client = FytModuleClient(
        context = context,
        action = FytRadio.ACTION,
        tag = TAG,
        callbackCodes = REGISTER_CODES,
        onUpdate = ::handleCallback,
    )

    private fun restoreLastStation(): State {
        val band = if (prefs.contains(KEY_BAND)) prefs.getInt(KEY_BAND, FytRadio.Band.FM1) else null
        val freq = if (prefs.contains(KEY_FREQ)) prefs.getInt(KEY_FREQ, 0).takeIf { it > 0 } else null
        return State(
            band = band,
            frequency = freq,
            psName = prefs.getString(KEY_PS, "").orEmpty(),
            rdsText = prefs.getString(KEY_RDS, "").orEmpty(),
            catalogName = prefs.getString(KEY_CATALOG_NAME, "").orEmpty(),
            logoPath = prefs.getString(KEY_LOGO_PATH, null),
        )
    }

    private fun persistStation(s: State) {
        val freq = s.frequency ?: return
        if (freq <= 0 || freq == 0x10000) return
        prefs.edit {
            s.band?.let { putInt(KEY_BAND, it) }
            putInt(KEY_FREQ, freq)
            putString(KEY_PS, s.psName)
            putString(KEY_RDS, s.rdsText)
            putString(KEY_CATALOG_NAME, s.catalogName)
            if (!s.logoPath.isNullOrBlank()) putString(KEY_LOGO_PATH, s.logoPath)
        }
    }

    private fun handleCallback(code: Int, ints: IntArray?, floats: FloatArray?, strs: Array<String>?) {
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "callback code=$code ints=${ints?.joinToString()} strs=${strs?.joinToString()}")
        }
        val first = ints?.firstOrNull()
        val text = strs?.firstOrNull().orEmpty()
        var changedState: State? = null
        _state.update { s ->
            val updated = when (code) {
                FytRadio.Cb.BAND -> {
                    if (first != null && first >= 0) s.copy(band = first) else s
                }
                FytRadio.Cb.FREQUENCY -> applyRadioFrequency(s, first)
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
            if (updated == s) {
                changedState = null
                s
            } else {
                changedState = updated
                updated
            }
        }
        val finalState = changedState ?: return
        if (code == FytRadio.Cb.FREQUENCY || code == FytRadio.Cb.BAND ||
            code == FytRadio.Cb.PS_NAME || code == FytRadio.Cb.RDS_TEXT) {
            persistStation(finalState)
        }
    }

    fun start() = client.start()
    fun stop() {
        setKeepAlive(false)
        client.stop()
    }
    fun shutdown() = stop()

    /**
     * Удерживает процесс `com.syu.radio` (`FmService`) живым при активном FM-радио (`radio_type=4`),
     * т.к. `ServiceKeeper` в `com.syu.ms` шлёт ошибочный action и `ActivityManager` убивает процесс
     * как `empty`, вызывая `sqlfmserver binderDied() -> powerDown -> closeDev`.
     */
    fun setKeepAlive(active: Boolean) {
        if (!isNativeRadio()) return
        synchronized(keepAliveLock) {
            if (active) {
                if (keepAliveBound) return
                val intent = Intent(ACTION_RADIO_KEEP_ALIVE).setPackage(RADIO_PKG)
                keepAliveBound = runCatching {
                    context.bindService(intent, keepAliveConnection, Context.BIND_AUTO_CREATE)
                }.onFailure {
                    Log.w(TAG, "com.syu.radio keepAlive bind failed", it)
                }.getOrDefault(false)
            } else {
                if (!keepAliveBound) return
                runCatching { context.unbindService(keepAliveConnection) }
                keepAliveBound = false
            }
        }
    }

    fun next() = client.command(FytRadio.Cmd.NEXT_CHANNEL)
    fun prev() = client.command(FytRadio.Cmd.PREV_CHANNEL)
    fun seekUp() = client.command(FytRadio.Cmd.SEEK_UP)
    fun seekDown() = client.command(FytRadio.Cmd.SEEK_DOWN)
    fun freqUp() = client.command(FytRadio.Cmd.FREQ_UP)
    fun freqDown() = client.command(FytRadio.Cmd.FREQ_DOWN)
    fun scan() = client.command(FytRadio.Cmd.SCAN)
    fun selectChannel(stationId: Int) = client.command(FytRadio.Cmd.SELECT_CHANNEL, intArrayOf(stationId))
    fun setBand(band: Int) = client.command(FytRadio.Cmd.BAND, intArrayOf(band))
    fun setFrequency(band: Int, frequency: Int) = client.command(FytRadio.Cmd.FREQ, intArrayOf(band, frequency))

    fun setPower(on: Boolean) {
        val cur = _state.value.powerOn
        val arg = when {
            isToggleOnlyRadio() -> {
                if (cur == on) return
                FytRadio.Power.TOGGLE
            }
            on -> FytRadio.Power.ON
            else -> FytRadio.Power.OFF
        }
        client.command(FytRadio.Cmd.POWER_ON, intArrayOf(arg))
        _state.update { it.copy(powerOn = on) }
    }

    /** Локальная синхронизация состояния с MAIN APP_ID (обратного колбэка power нет). */
    fun markPower(on: Boolean) {
        _state.update { if (it.powerOn != on) it.copy(powerOn = on) else it }
    }

    fun togglePower() {
        var nextState = false
        _state.update { s ->
            nextState = !s.powerOn
            s.copy(powerOn = nextState)
        }
        val arg = if (isToggleOnlyRadio()) FytRadio.Power.TOGGLE
        else if (nextState) FytRadio.Power.ON else FytRadio.Power.OFF
        client.command(FytRadio.Cmd.POWER_ON, intArrayOf(arg))
    }

    fun updateStationMeta(freq: Int?, resolvedPath: String?, catalogName: String?) {
        var persisted: State? = null
        _state.update { cur ->
            if (cur.frequency != freq) {
                persisted = null
                return@update cur
            }
            val nextPath = resolvedPath?.takeIf { it.isNotBlank() } ?: cur.logoPath
            val nextName = catalogName?.trim()?.takeIf { it.isNotEmpty() } ?: cur.catalogName
            if (nextPath == cur.logoPath && nextName == cur.catalogName) {
                persisted = null
                cur
            } else {
                val updated = cur.copy(logoPath = nextPath, catalogName = nextName)
                persisted = updated
                updated
            }
        }
        persisted?.let(::persistStation)
    }

    /** Native sqlfmserver (`radio_type=4`): питание FM управляется через MAIN `APP_ID`, а не `cmd 25`. */
    fun isNativeRadio(): Boolean = radioType == "4"

    /** На radio_type=3/4 C2606b/C2607c игнорируют 0/1 и требуют cmd 25 [2] (toggle). */
    private fun isToggleOnlyRadio(): Boolean = radioType == "3" || radioType == "4"

    fun setMute(muted: Boolean) = client.command(FytRadio.Cmd.SET_MUTE, intArrayOf(if (muted) 1 else 0))

    fun formatFrequency(band: Int?, raw: Int?): String = Companion.formatFrequency(band, raw)

    fun formatBand(band: Int?): String = Companion.formatBand(band)
}

/** Применяет входящую частоту из `Cb.FREQUENCY`, игнорируя стартовые sentinel-значения (`<= 0`, `0x10000`). */
internal fun applyRadioFrequency(state: RadioController.State, incoming: Int?): RadioController.State {
    if (incoming == null || incoming <= 0 || incoming == 0x10000) return state
    return if (incoming != state.frequency) {
        state.copy(frequency = incoming, logoPath = null, catalogName = "", psName = "", rdsText = "")
    } else {
        state
    }
}
