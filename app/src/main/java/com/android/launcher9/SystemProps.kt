package com.android.launcher9

import android.util.Log

/** Безопасный доступ к android.os.SystemProperties через reflection. */
object SystemProps {
    private const val TAG = "SystemProps"

    private val systemProperties: Class<*>? by lazy {
        runCatching { Class.forName("android.os.SystemProperties") }
            .onFailure { Log.w(TAG, "SystemProperties unavailable", it) }
            .getOrNull()
    }

    fun get(key: String, def: String = ""): String = try {
        systemProperties?.getMethod("get", String::class.java, String::class.java)
            ?.invoke(null, key, def) as? String ?: def
    } catch (t: Throwable) {
        def
    }

    fun set(key: String, value: String): Boolean = try {
        systemProperties?.getMethod("set", String::class.java, String::class.java)
            ?.invoke(null, key, value)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "setprop $key failed", t)
        false
    }
}
