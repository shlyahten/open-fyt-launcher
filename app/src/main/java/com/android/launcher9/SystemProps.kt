package com.android.launcher9

import android.util.Log
import java.lang.reflect.Method

/** Безопасный доступ к android.os.SystemProperties через лениво-кэшированную reflection. */
object SystemProps {
    private const val TAG = "SystemProps"

    private val systemProperties: Class<*>? by lazy {
        runCatching { Class.forName("android.os.SystemProperties") }
            .onFailure { Log.w(TAG, "SystemProperties unavailable", it) }
            .getOrNull()
    }

    private val getMethod: Method? by lazy {
        runCatching {
            systemProperties?.getMethod("get", String::class.java, String::class.java)
        }.getOrNull()
    }

    private val setMethod: Method? by lazy {
        runCatching {
            systemProperties?.getMethod("set", String::class.java, String::class.java)
        }.getOrNull()
    }

    fun get(key: String, def: String = ""): String = try {
        getMethod?.invoke(null, key, def) as? String ?: def
    } catch (_: Throwable) {
        def
    }

    fun set(key: String, value: String): Boolean = try {
        val m = setMethod ?: return false
        m.invoke(null, key, value)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "setprop $key failed", t)
        false
    }
}
