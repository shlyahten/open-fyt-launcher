package com.android.launcher9

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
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
    }

    override fun onListenerConnected() {
        System.err.println("L9 NLS listener connected")
        Log.i(TAG, "listener connected")
        pollMediaSessions()
        activeNotifications?.forEach { handle(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { handle(it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Не стираем метаданные: плеер может просто обновить нотификацию.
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
        val controllers = activeControllers()
        if (controllers.none { it.packageName == sbn.packageName && it.playbackState != null }) {
            return
        }
        pollMediaSessions()
        val extras = sbn.notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        // EXTRA_LARGE_ICON может содержать и Bitmap, и Icon (нельзя кастовать вслепую).
        val largeIcon: Bitmap? = extras?.let { ex ->
            @Suppress("DEPRECATION")
            val parcelable: android.os.Parcelable? =
                ex.getParcelable(Notification.EXTRA_LARGE_ICON)
            when (parcelable) {
                is Bitmap -> parcelable
                is android.graphics.drawable.Icon -> runCatching {
                    parcelable.loadDrawable(this)?.let { d ->
                        val w = d.intrinsicWidth.takeIf { it > 0 } ?: 512
                        val h = d.intrinsicHeight.takeIf { it > 0 } ?: 512
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                            d.setBounds(0, 0, w, h)
                            d.draw(android.graphics.Canvas(bmp))
                        }
                    }
                }.getOrNull()
                else -> null
            }
        }
        if (title.isNullOrBlank() && text.isNullOrBlank()) return
        val artKey = largeIcon?.let { bmp ->
            "nls:${sbn.packageName}:${title.orEmpty()}".also { key ->
                ArtworkLoader.put(key, bmp)
            }
        }
        val current = MediaState.info.value
        MediaState.update(
            current.copy(
                title = title ?: current.title,
                artist = text ?: current.artist,
                albumArtKey = artKey ?: current.albumArtKey,
                sourcePackage = sbn.packageName
            )
        )
    }

    /** Активные MediaSession: самые полные метаданные (включая обложку-битмап). */
    fun pollMediaSessions() {
        // Только музыкальные пакеты: чужая сессия (видео/YouTube) не должна
        // подменять «сейчас играет».
        val controller = activeControllers().firstOrNull { it.packageName in MUSIC_PACKAGES }
            ?: return
        applyController(controller)
    }

    private fun activeControllers(): List<MediaController> {
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE)
            as? MediaSessionManager ?: return emptyList()
        val component = ComponentName(this, LauncherNotificationListener::class.java)
        return runCatching { manager.getActiveSessions(component) }.getOrDefault(emptyList())
    }

    private fun applyController(controller: MediaController) {
        val metadata: MediaMetadata = controller.metadata ?: return
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val art: Bitmap? = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val artKey = art?.let { bmp ->
            "session:${controller.packageName}:$title".also { key ->
                ArtworkLoader.put(key, bmp)
            }
        } ?: MediaState.info.value.albumArtKey
        val stateCode = controller.playbackState?.state ?: PlaybackState.STATE_NONE
        val playing = stateCode == PlaybackState.STATE_PLAYING ||
            stateCode == PlaybackState.STATE_BUFFERING
        val position = controller.playbackState?.position ?: 0L
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        MediaState.update(
            MediaState.Info(
                title = title.ifBlank { MediaState.info.value.title },
                artist = artist.ifBlank { album },
                playing = playing,
                positionMs = position,
                durationMs = duration,
                albumArtKey = artKey,
                sourcePackage = controller.packageName
            )
        )
    }
}
