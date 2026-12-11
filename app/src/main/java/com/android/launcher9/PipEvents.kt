package com.android.launcher9

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** События PiP (broadcast-команды FYT). */
object PipEvents {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events

    fun emit(event: String) {
        _events.tryEmit(event)
    }
}
