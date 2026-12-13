package com.android.launcher9

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Состояние для топ-бара (ll_top_menu): шина SystemUI + локальные источники —
 * ConnectivityManager и BluetoothAdapter читаются прямо в Activity,
 * а signal/weather/wifi/bt/bt.battery приходят через MusicReceiverService.
 */
object SystemUiState {

    data class Info(
        val signal: String? = null,
        val weather: String? = null,
        val wifi: String? = null,
        val bt: String? = null,
        /** Заряд батареи BT-устройства, %; -1 — неизвестно. */
        val btBattery: Int = -1,
        /** Индикатор голосового помощника (top_ll_voice). */
        val voice: Boolean = false
    )

    private val _info = MutableStateFlow(Info())
    val info: StateFlow<Info> = _info

    fun update(transform: (Info) -> Info) {
        _info.value = transform(_info.value)
    }
}
