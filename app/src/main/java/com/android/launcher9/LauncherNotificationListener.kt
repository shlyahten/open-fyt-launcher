package com.android.launcher9

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Программная активация NotificationListenerService (Этап 9.1):
 * приложение работает под uid=1000 с WRITE_SECURE_SETTINGS, поэтому
 * добавляем себя в enabled_notification_listeners без настроек Android.
 * Повторные вызовы не дублируют запись; SecurityException логируем.
 */
object NlsActivator {

    private const val TAG = "NlsActivator"

    private const val SETTING = "enabled_notification_listeners"

    fun ensure(context: Context) {
        try {
            val component = ComponentName(context, LauncherNotificationListener::class.java)
            val current = Settings.Secure.getString(
                context.contentResolver, SETTING
            ).orEmpty()
            // Формат набора: "pkg/cls:pkg/cls". Суффикс ":userId" здесь НЕДОПУСТИМ:
            // NotificationManagerService не может распарсить компонент, отклоняет
            // всё значение и слушатель не включается.
            val entries = current.split(':').mapNotNull {
                ComponentName.unflattenFromString(it)
            }
            if (component in entries) return
            val updated = (entries.map { it.flattenToString() } +
                component.flattenToString()).joinToString(":")
            val written = runCatching {
                Settings.Secure.putString(context.contentResolver, SETTING, updated)
            }.getOrDefault(false)
            if (written) {
                Log.i(TAG, "notification listener enabled: $component")
            } else {
                Log.w(TAG, "putString($SETTING) returned false")
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "cannot enable notification listener", e)
        } catch (t: Throwable) {
            Log.w(TAG, "enable notification listener failed", t)
        }
    }
}

/**
 * Прямое чтение метаданных плееров (Spotify/Poweramp/Яндекс.Музыка и др.)
 * из нотификаций + MediaSession. Сервис не удерживает Activity/Context:
 * пишет только в MediaState/MediaSession-доступные синглтоны.
 */
class LauncherNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "LauncherNLS"

        val MUSIC_PACKAGES = setOf(
            "com.spotify.music",
            "com.maxmpz.audioplayer",
            "com.maxmpz.audioplayerpro",
            "ru.yandex.music",
            "com.syu.music",
            "com.yf.teyesspotify",
            "com.ty.teyesspotify"
        )

        fun isPlayingState(stateCode: Int?): Boolean =
            stateCode == PlaybackState.STATE_PLAYING || stateCode == PlaybackState.STATE_BUFFERING

        fun activeControllers(context: Context): List<MediaController> {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE)
                as? MediaSessionManager ?: return emptyList()
            val component = ComponentName(context, LauncherNotificationListener::class.java)
            return runCatching { manager.getActiveSessions(component) }.getOrDefault(emptyList())
        }

        fun applyControllerMetadata(context: Context, controller: MediaController) {
            val metadata: MediaMetadata = controller.metadata ?: return
            val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
            val resolvedTitle = title.ifBlank { MediaState.info.value.title }
            val cur = MediaState.info.value
            val sameTrack = cur.sourcePackage == controller.packageName && cur.title == resolvedTitle

            val art = pickBestMediaBitmap(metadata)
            val candidateKey = art?.let { "session:${controller.packageName}:$resolvedTitle" }
            val artKey = chooseBestArtKey(
                candidateKey = candidateKey,
                candidateBitmap = art,
                sameTrack = sameTrack,
                currentKey = cur.albumArtKey,
            )
            val artPath = extractMediaArtUri(metadata) ?: if (sameTrack) cur.albumArtPath else null

            val pb = controller.playbackState
            val playing = isPlayingState(pb?.state)
            val position = pb?.position ?: 0L
            val now = SystemClock.elapsedRealtime()
            val updatedElapsed = pb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: now
            val speed = pb?.playbackSpeed?.takeIf { it > 0f } ?: 1f
            val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)

            val candidate = MediaState.Info(
                title = resolvedTitle,
                artist = artist.ifBlank { album },
                playing = playing,
                positionMs = position,
                durationMs = duration,
                albumArtPath = artPath,
                albumArtKey = artKey,
                sourcePackage = controller.packageName,
                positionUpdatedElapsedMs = updatedElapsed,
                playbackSpeed = speed,
            )
            val (reconciledPos, reconciledAt) = reconcilePlaybackPosition(cur, candidate, now)
            val updated = candidate.copy(
                positionMs = reconciledPos,
                positionUpdatedElapsedMs = reconciledAt,
            )
            if (updated != cur) {
                MediaState.update(updated)
            }
        }

        private fun pickBestMediaBitmap(metadata: MediaMetadata): Bitmap? {
            val candidates = listOf(
                MediaMetadata.METADATA_KEY_ALBUM_ART,
                MediaMetadata.METADATA_KEY_ART,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON,
            )
            var best: Bitmap? = null
            for (key in candidates) {
                val bmp = runCatching { metadata.getBitmap(key) }.getOrNull() ?: continue
                if (best == null || bmp.width.toLong() * bmp.height > best.width.toLong() * best.height) {
                    best = bmp
                }
            }
            return best
        }

        private fun extractMediaArtUri(metadata: MediaMetadata): String? {
            val keys = listOf(
                MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
            )
            for (key in keys) {
                val resolved = resolveArtworkUri(runCatching { metadata.getString(key) }.getOrNull())
                if (resolved != null) return resolved
            }
            return null
        }

        internal fun chooseBestArtKey(
            candidateKey: String?,
            candidateBitmap: Bitmap?,
            sameTrack: Boolean,
            currentKey: String?,
        ): String? {
            if (candidateBitmap == null || candidateKey == null) {
                return if (sameTrack) currentKey else null
            }
            if (sameTrack) {
                val existingCurrent = ArtworkLoader.peek(currentKey)
                if (existingCurrent != null && !ArtworkLoader.isBetterOrEqual(candidateBitmap, existingCurrent)) {
                    return currentKey
                }
                val candidateArea = candidateBitmap.width.toLong() * candidateBitmap.height
                if (existingCurrent != null &&
                    existingCurrent.width.toLong() * existingCurrent.height >= candidateArea
                ) {
                    return currentKey
                }
                val existingSameKey = if (candidateKey != currentKey) ArtworkLoader.peek(candidateKey) else null
                if (existingSameKey != null &&
                    existingSameKey.width.toLong() * existingSameKey.height >= candidateArea
                ) {
                    return candidateKey
                }
            }
            ArtworkLoader.put(candidateKey, candidateBitmap)
            return candidateKey
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val trackedCallbacks = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        syncSessionCallbacks(sessions.orEmpty())
        pollMediaSessions(sessions.orEmpty())
    }
    private var sessionsListenerRegistered = false

    override fun onListenerConnected() {
        Log.i(TAG, "listener connected")
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        val component = ComponentName(this, LauncherNotificationListener::class.java)
        if (manager != null && !sessionsListenerRegistered) {
            runCatching {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, component, mainHandler)
                sessionsListenerRegistered = true
            }
        }
        val controllers = activeControllers(this)
        syncSessionCallbacks(controllers)
        pollMediaSessions(controllers)
        activeNotifications?.forEach { handle(it) }
    }

    override fun onDestroy() {
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (sessionsListenerRegistered) {
            runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
            sessionsListenerRegistered = false
        }
        trackedCallbacks.values.forEach { (controller, cb) ->
            runCatching { controller.unregisterCallback(cb) }
        }
        trackedCallbacks.clear()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { handle(it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg !in MUSIC_PACKAGES) return
        // Не стираем метаданные: плеер может просто обновить нотификацию,
        // но если его MediaSession уже исчезла или не играет — ставим паузу.
        val controllers = activeControllers(this)
        syncSessionCallbacks(controllers)
        if (controllers.none { it.packageName == pkg && isPlayingState(it.playbackState?.state) }) {
            pauseIfSourceMatches(pkg)
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        // Чужой extras не должен ронять NLS: на ГУ Spotify кладёт Icon в
        // EXTRA_LARGE_ICON → ClassCastException, сервис восстанавливается через час.
        try {
            handleNotification(sbn)
        } catch (t: Throwable) {
            Log.w(TAG, "notification handling failed", t)
        }
    }

    private fun handleNotification(sbn: StatusBarNotification) {
        if (sbn.packageName !in MUSIC_PACKAGES) return
        // Только пакеты с реальной активной медиасессией: обычные нотификации
        // плеера («доступно обновление») не должны попадать в «сейчас играет».
        // Список сессий запрашиваем ОДИН раз: getActiveSessions — binder-вызов,
        // а нотификации плеер шлёт на каждый кадр прогресса.
        val controllers = activeControllers(this)
        syncSessionCallbacks(controllers)
        val matchingController = controllers.firstOrNull {
            it.packageName == sbn.packageName && it.playbackState != null
        } ?: return

        // Если уже играет другой плеер или в MediaState зафиксирована живая сессия другого
        // плеера, фоновая нотификация паузного пакета не должна перетирать виджет.
        val anotherPlaying = controllers.any {
            it.packageName in MUSIC_PACKAGES &&
                it.packageName != sbn.packageName &&
                isPlayingState(it.playbackState?.state)
        }
        if (anotherPlaying) return
        val preCurrent = MediaState.info.value
        val sbnIsPlaying = controllers.any {
            it.packageName == sbn.packageName && isPlayingState(it.playbackState?.state)
        }
        if (!sbnIsPlaying &&
            preCurrent.sourcePackage != null &&
            preCurrent.sourcePackage != sbn.packageName &&
            controllers.any { it.packageName == preCurrent.sourcePackage }
        ) {
            return
        }

        val extras = sbn.notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

        // На частых прогресс-нотификациях (~500мс) уже отслеживаемого плеера с метаданными
        // и кэшированной обложкой не дёргаем повторно pollMediaSessions / Canvas-растеризацию.
        val trackedWithMetadata = matchingController.metadata != null &&
            matchingController.sessionToken in trackedCallbacks
        val alreadyUpToDate = trackedWithMetadata &&
            preCurrent.sourcePackage == sbn.packageName &&
            !title.isNullOrBlank() &&
            preCurrent.title == title &&
            preCurrent.albumArtKey != null &&
            ArtworkLoader.peek(preCurrent.albumArtKey) != null
        if (alreadyUpToDate) return

        pollMediaSessions(controllers)
        if (title.isNullOrBlank() && text.isNullOrBlank()) return

        val current = MediaState.info.value
        val nextTitle = title ?: current.title
        val nextArtist = text ?: current.artist
        val sameTrack = current.sourcePackage == sbn.packageName && current.title == title.orEmpty()
        val hasCachedArt = sameTrack &&
            current.albumArtKey != null &&
            ArtworkLoader.peek(current.albumArtKey) != null
        if (hasCachedArt && nextTitle == current.title && nextArtist == current.artist) {
            return
        }

        val notifBitmap = if (hasCachedArt) null else extractNotificationBitmap(extras)
        val bestKey = chooseBestArtKey(
            candidateKey = notifBitmap?.let { "nls:${sbn.packageName}:${title.orEmpty()}" },
            candidateBitmap = notifBitmap,
            sameTrack = sameTrack,
            currentKey = current.albumArtKey,
        )
        val updated = current.copy(
            title = nextTitle,
            artist = nextArtist,
            albumArtKey = bestKey,
            albumArtPath = if (sameTrack) current.albumArtPath else null,
            sourcePackage = sbn.packageName,
        )
        if (updated != current) {
            MediaState.update(updated)
        }
    }

    private fun extractNotificationBitmap(extras: Bundle?): Bitmap? {
        if (extras == null) return null
        val keys = listOf(
            Notification.EXTRA_PICTURE,
            "android.largeIcon.big",
            Notification.EXTRA_LARGE_ICON,
        )
        var best: Bitmap? = null
        for (key in keys) {
            @Suppress("DEPRECATION")
            val parcelable: android.os.Parcelable? = extras.getParcelable(key)
            val bmp = when (parcelable) {
                is Bitmap -> parcelable
                is android.graphics.drawable.Icon -> runCatching {
                    parcelable.loadDrawable(this)?.let { d ->
                        val w = d.intrinsicWidth.takeIf { it > 0 } ?: 512
                        val h = d.intrinsicHeight.takeIf { it > 0 } ?: 512
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { created ->
                            d.setBounds(0, 0, w, h)
                            d.draw(android.graphics.Canvas(created))
                        }
                    }
                }.getOrNull()
                else -> null
            } ?: continue
            if (best == null || bmp.width.toLong() * bmp.height > best.width.toLong() * best.height) {
                best = bmp
            }
        }
        return best
    }

    private fun syncSessionCallbacks(controllers: List<MediaController>) {
        val musicControllers = controllers.filter { it.packageName in MUSIC_PACKAGES }
        val activeTokens = musicControllers.map { it.sessionToken }.toSet()
        val stale = trackedCallbacks.keys.filter { it !in activeTokens }
        stale.forEach { token ->
            trackedCallbacks.remove(token)?.let { (controller, cb) ->
                runCatching { controller.unregisterCallback(cb) }
                if (musicControllers.none { it.packageName == controller.packageName }) {
                    pauseIfSourceMatches(controller.packageName)
                }
            }
        }
        for (controller in musicControllers) {
            if (controller.sessionToken in trackedCallbacks) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    pollMediaSessions(activeControllers(this@LauncherNotificationListener))
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    pollMediaSessions(activeControllers(this@LauncherNotificationListener))
                }

                override fun onSessionDestroyed() {
                    val remaining = activeControllers(this@LauncherNotificationListener)
                    syncSessionCallbacks(remaining)
                    if (remaining.none { it.packageName == controller.packageName }) {
                        pauseIfSourceMatches(controller.packageName)
                    }
                    pollMediaSessions(remaining)
                }
            }
            runCatching {
                controller.registerCallback(cb, mainHandler)
                trackedCallbacks[controller.sessionToken] = controller to cb
            }
        }
    }

    private fun pauseIfSourceMatches(pkg: String) {
        val cur = MediaState.info.value
        if (cur.playing && cur.sourcePackage == pkg) {
            MediaState.update(markPausedAtCurrentPosition(cur, SystemClock.elapsedRealtime()))
        }
    }

    /** Активные MediaSession: самые полные метаданные (включая обложку-битмап и URI). */
    fun pollMediaSessions(sessions: List<MediaController> = activeControllers(this)) {
        // Только музыкальные пакеты: чужая сессия (видео/YouTube) не должна
        // подменять «сейчас играет». Приоритет: реально играющий плеер ->
        // сохранённый/текущий источник -> первая музыкальная сессия.
        val matching = sessions.filter { it.packageName in MUSIC_PACKAGES }
        val preferredPkg = SystemProps.get("persist.launcher.music.pkg").takeIf { it.isNotBlank() }
        val currentPkg = MediaState.info.value.sourcePackage
        val controller = matching.firstOrNull { isPlayingState(it.playbackState?.state) }
            ?: preferredPkg?.let { pkg -> matching.firstOrNull { it.packageName == pkg } }
            ?: currentPkg?.let { pkg -> matching.firstOrNull { it.packageName == pkg } }
            ?: matching.firstOrNull()
        if (controller == null) {
            if (currentPkg != null && currentPkg in MUSIC_PACKAGES) {
                pauseIfSourceMatches(currentPkg)
            }
            return
        }
        applyControllerMetadata(this, controller)
    }
}
