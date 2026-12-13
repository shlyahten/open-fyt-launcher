package com.android.launcher9

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Погода для `top_ll_menu` без сторонних библиотек и API-ключа.
 *
 * Источник — wttr.in: `https://wttr.in/?format=%t|%C` отдаёт строку вида `+12°C|Ясно`.
 * Сеть только `HttpURLConnection` (Retrofit/OkHttp в проекте запрещены), всё в
 * `Dispatchers.IO`, поэтому UI не блокируется.
 *
 * Кэш — `SharedPreferences("launcher9_weather")` (`text` / `temp` / `updated_at`):
 * при старте и при любой сетевой ошибке наружу отдаётся последнее успешное значение,
 * а не сброс в `null`. Если кэша ещё нет — пустой [State].
 *
 * Таймер: [start] делает немедленный [refresh] и затем обновляет данные каждые
 * 30 минут. [stop] отменяет scope; повторный [start] создаёт его заново
 * (stop/start идемпотентны, дубли таймеров не плодятся). Контекст в полях
 * не хранится — только `applicationContext` внутри вызова, утечек нет.
 */
object WeatherController {

    private const val TAG = "WeatherController"

    /** Период фонового обновления, мс (30 минут). */
    private const val REFRESH_INTERVAL_MS = 30 * 60 * 1000L
    /** Не дёргаем сеть чаще этого при повторных onResume (кэш ещё свежий). */
    private const val MIN_REFRESH_GAP_MS = 10 * 60 * 1000L
    private const val TIMEOUT_MS = 5000
    /** Ответ wttr.in — одна короткая строка; больше не читаем (защита от мусора). */
    private const val MAX_BODY_CHARS = 4096

    private const val PREFS_NAME = "launcher9_weather"
    private const val KEY_TEXT = "text"
    private const val KEY_TEMP = "temp"
    private const val KEY_UPDATED_AT = "updated_at"

    private const val URL_WTTR = "https://wttr.in/?format=%t|%C"

    data class State(
        val text: String? = null,   // условие, напр. "Ясно"
        val temp: String? = null,   // температура, напр. "+12°C"
        val updatedAt: Long = 0L    // epoch millis последнего успешного обновления
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Собственный scope погоды; живёт до [stop], после — пересоздаётся пустым. */
    private var scope: CoroutineScope? = null
    private var timerJob: Job? = null

    /**
     * Запускает фоновое обновление: немедленный [refresh] + цикл каждые 30 минут.
     * Повторный вызов при работающем таймере игнорируется (без дублей).
     */
    fun start(context: Context) {
        if (timerJob?.isActive == true) {
            Log.d(TAG, "start ignored: timer already running")
            return
        }
        // applicationContext не хранится в полях — только на время работы корутин.
        val appContext = context.applicationContext ?: context
        val running = ensureScope()
        // Троттлинг: onResume/onPause дергают start/stop, но не чаще MIN_REFRESH_GAP_MS.
        val last = _state.value.updatedAt
        if (last == 0L || System.currentTimeMillis() - last > MIN_REFRESH_GAP_MS) {
            refresh(appContext)
        }
        timerJob = running.launch {
            while (isActive) {
                delay(REFRESH_INTERVAL_MS)
                refresh(appContext)
            }
        }
        Log.i(TAG, "started, interval=${REFRESH_INTERVAL_MS}ms")
    }

    /** Останавливает таймер и все текущие запросы; следующий [start] создаст scope заново. */
    @Suppress("UNUSED_PARAMETER")
    fun stop(context: Context) {
        timerJob?.cancel()
        timerJob = null
        scope?.cancel()
        scope = null
        Log.i(TAG, "stopped")
    }

    /**
     * Немедленная загрузка в фоне (UI не блокируется).
     * При успехе обновляет [state] и кэш; при ошибке оставляет последний кэш.
     */
    fun refresh(context: Context) {
        val appContext = context.applicationContext ?: context
        ensureScope().launch {
            try {
                // Сначала последний кэш — чтобы UI не мигал пустотой.
                restoreCache(appContext)
                val parsed = fetch()
                if (parsed != null) {
                    val fresh = State(parsed.first, parsed.second, System.currentTimeMillis())
                    _state.value = fresh
                    saveCache(appContext, fresh)
                    Log.d(TAG, "updated: ${fresh.temp} / ${fresh.text}")
                } else {
                    Log.w(TAG, "no data, keeping cache")
                    restoreCache(appContext)
                }
            } catch (t: Throwable) {
                // Сеть/парсинг/кэш не должны крашить лаунчер.
                Log.w(TAG, "refresh failed", t)
                restoreCache(appContext)
            }
        }
    }

    private fun ensureScope(): CoroutineScope {
        val existing = scope
        if (existing != null && existing.isActive) return existing
        val fresh = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = fresh
        return fresh
    }

    /**
     * GET к wttr.in. Возвращает `temp to text` или `null` при любой ошибке.
     * Вызывается только из IO-корутины.
     */
    private fun fetch(): Pair<String, String>? {
        var connection: HttpURLConnection? = null
        return try {
            val conn = URL(URL_WTTR).openConnection() as HttpURLConnection
            connection = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            // wttr.in по UA выбирает представление; curl-подобный UA даёт plain text.
            conn.setRequestProperty("User-Agent", "curl/7.88.1")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "http ${conn.responseCode}")
                null
            } else {
                val body = conn.inputStream?.use { readBody(it) }
                if (body == null) null else parse(body)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "fetch failed", t)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Чтение ответа в UTF-8, не более [MAX_BODY_CHARS] символов. */
    private fun readBody(stream: InputStream): String {
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            val buffer = CharArray(512)
            while (sb.length < MAX_BODY_CHARS) {
                val read = reader.read(buffer)
                if (read <= 0) break
                sb.append(buffer, 0, read)
            }
        }
        return sb.toString()
    }

    /** `+12°C|Ясно` -> `"+12°C" to "Ясно"`; иначе (html/ошибка) `null`. */
    private fun parse(body: String): Pair<String, String>? {
        val parts = body.trim().split("|")
        if (parts.size < 2) return null
        val temp = parts[0].trim()
        val text = parts[1].trim()
        if (temp.isEmpty() || text.isEmpty()) return null
        return temp to text
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Подставляет кэш, если в [state] ещё нет данных (старт или ошибка сети). */
    private fun restoreCache(context: Context) {
        try {
            val current = _state.value
            if (current.text != null || current.temp != null) return
            val p = prefs(context)
            val text = p.getString(KEY_TEXT, null)
            val temp = p.getString(KEY_TEMP, null)
            if (text == null && temp == null) return
            _state.value = State(text, temp, p.getLong(KEY_UPDATED_AT, 0L))
            Log.d(TAG, "restored from cache: $temp / $text")
        } catch (t: Throwable) {
            Log.w(TAG, "cache read failed", t)
        }
    }

    private fun saveCache(context: Context, state: State) {
        try {
            prefs(context).edit()
                .putString(KEY_TEXT, state.text)
                .putString(KEY_TEMP, state.temp)
                .putLong(KEY_UPDATED_AT, state.updatedAt)
                .apply()
        } catch (t: Throwable) {
            Log.w(TAG, "cache write failed", t)
        }
    }
}
