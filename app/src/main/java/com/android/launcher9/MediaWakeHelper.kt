package com.android.launcher9

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Помощник управления музыкальными плеерами: выбор плеера, кэширование
 * `preferredPlayer` в памяти, пробуждение холодного плеера через `MediaBrowserService`
 * / `MEDIA_BUTTON` / Poweramp API и отправка транспортных команд.
 */
class MediaWakeHelper(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onExternalLaunch: () -> Unit,
) {
    companion object {
        private const val PREFS_MEDIA = "launcher9_media"
        private const val KEY_PREFERRED_PLAYER = "preferred_player"
        val MUSIC_PLAYERS = listOf(
            "ru.yandex.music",
            "com.spotify.music",
            "com.maxmpz.audioplayer",
            "com.maxmpz.audioplayerpro",
            "com.syu.music",
        )
    }

    private data class PlayerChoice(
        val pkg: String?,
        val title: String,
        val subtitle: String,
        val icon: Drawable?,
    )

    private var wakeBrowser: MediaBrowser? = null
    private var wakeJob: Job? = null
    private var cachedPreferredPlayer: String? = null
    private var preferredLoaded = false

    fun preferredPlayer(): String? {
        if (!preferredLoaded) {
            cachedPreferredPlayer = context.getSharedPreferences(PREFS_MEDIA, Context.MODE_PRIVATE)
                .getString(KEY_PREFERRED_PLAYER, null)
                ?.takeIf { it.isNotBlank() }
                ?: SystemProps.get("persist.launcher.music.pkg").takeIf { it.isNotBlank() }
            preferredLoaded = true
        }
        return cachedPreferredPlayer
    }

    fun savePreferredPlayer(pkg: String) {
        if (cachedPreferredPlayer == pkg && preferredLoaded) return
        cachedPreferredPlayer = pkg
        preferredLoaded = true
        context.getSharedPreferences(PREFS_MEDIA, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_PLAYER, pkg)
            .apply()
        SystemProps.set("persist.launcher.music.pkg", pkg)
    }

    fun ensureMediaSource() {
        if (ServiceLocator.source.appId() == FytMain.AppId.RADIO) {
            if (!ServiceLocator.radio.isNativeRadio()) {
                ServiceLocator.radio.setPower(false)
            }
            ServiceLocator.source.setAppId(FytMain.AppId.NONE)
        }
    }

    fun seekToMediaPosition(posMs: Long) {
        val controllers = LauncherNotificationListener.activeControllers(context)
        val currentPkg = MediaState.info.value.sourcePackage
        val target = currentPkg?.let { pkg -> controllers.firstOrNull { it.packageName == pkg } }
            ?: controllers.firstOrNull { it.packageName in LauncherNotificationListener.MUSIC_PACKAGES }
            ?: controllers.firstOrNull()
        if (target != null) {
            runCatching { target.transportControls.seekTo(posMs) }
        }
    }

    fun showMusicPlayerPicker() {
        val pm = context.packageManager
        val activePkg = MediaState.info.value.sourcePackage
        val savedPkg = preferredPlayer()
        val known = listOf(
            "ru.yandex.music" to Pair(context.getString(R.string.player_yandex_music), R.drawable.ic_music),
            "com.spotify.music" to Pair(context.getString(R.string.player_spotify), R.drawable.ic_spotify),
            "com.maxmpz.audioplayer" to Pair(context.getString(R.string.player_poweramp), R.drawable.ic_music),
            "com.maxmpz.audioplayerpro" to Pair(context.getString(R.string.player_poweramp), R.drawable.ic_music),
            "com.syu.music" to Pair(context.getString(R.string.player_stock), R.drawable.ic_album_cover),
        )
        val options = mutableListOf<PlayerChoice>()
        for ((pkg, meta) in known) {
            pm.getLaunchIntentForPackage(pkg) ?: continue
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                ?: ContextCompat.getDrawable(context, meta.second)
            val sub = when (pkg) {
                activePkg -> "Сейчас играет"
                savedPkg -> "Выбран по умолчанию"
                else -> pkg
            }
            options += PlayerChoice(pkg, meta.first, sub, icon)
        }
        options += PlayerChoice(
            pkg = null,
            title = context.getString(R.string.music_other_player),
            subtitle = "Выбрать из установленных приложений",
            icon = ContextCompat.getDrawable(context, R.drawable.ic_apps),
        )
        val adapter = object : ArrayAdapter<PlayerChoice>(context, android.R.layout.select_dialog_item, options) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.item_player_choice, parent, false)
                val item = options[position]
                row.findViewById<ImageView>(R.id.ivPlayerIcon).setImageDrawable(item.icon)
                row.findViewById<TextView>(R.id.tvPlayerName).text = item.title
                row.findViewById<TextView>(R.id.tvPlayerSub).text = item.subtitle
                return row
            }
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.music_choose_player)
            .setAdapter(adapter) { _, which ->
                val choice = options[which]
                if (choice.pkg != null) {
                    switchPlayerInWidget(choice.pkg)
                } else {
                    UiUtils.showAppPicker(context, context.getString(R.string.music_choose_player)) { pkg ->
                        switchPlayerInWidget(pkg)
                    }
                }
            }
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    fun switchPlayerInWidget(pkg: String) {
        savePreferredPlayer(pkg)
        ensureMediaSource()

        val controllers = LauncherNotificationListener.activeControllers(context)
        for (c in controllers) {
            if (c.packageName != pkg &&
                c.packageName in LauncherNotificationListener.MUSIC_PACKAGES &&
                LauncherNotificationListener.isPlayingState(c.playbackState?.state)
            ) {
                runCatching { c.transportControls.pause() }
            }
        }

        val target = controllers.firstOrNull { it.packageName == pkg }
        if (target != null) {
            runCatching { target.transportControls.play() }
            LauncherNotificationListener.applyControllerMetadata(context, target)
            if (target.metadata == null) {
                MediaState.updateSourcePackage(pkg)
            }
            UiUtils.toast(context, "Источник: ${appLabel(pkg)}")
            return
        }

        MediaState.updateSourcePackage(pkg)
        wakePlayer(pkg, openIfUnavailable = true)
    }

    fun cancelWakeBrowser() {
        wakeJob?.cancel()
        wakeJob = null
        wakeBrowser?.let { runCatching { it.disconnect() } }
        wakeBrowser = null
    }

    fun openActiveMusicApp() {
        val pkg = MediaState.info.value.sourcePackage ?: preferredPlayer()
        if (!pkg.isNullOrBlank() && context.packageManager.getLaunchIntentForPackage(pkg) != null) {
            ensureMediaSource()
            UiUtils.openPackageOr(context, pkg, null, onExternalLaunch)
        } else {
            openMusicPlayer()
        }
    }

    private fun openMusicPlayer() {
        val candidates = listOfNotNull(preferredPlayer()) + MUSIC_PLAYERS
        for (pkg in candidates.distinct()) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            ensureMediaSource()
            onExternalLaunch()
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return
        }
        UiUtils.toast(context, "Не найдено приложение плеера")
    }

    fun sendMediaKey(keyCode: Int) {
        val controllers = LauncherNotificationListener.activeControllers(context)
        val musicControllers = controllers.filter { it.packageName in LauncherNotificationListener.MUSIC_PACKAGES }

        if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            pauseOtherMusicControllers(musicControllers, exceptPkg = null)
            return
        }

        val statePkg = MediaState.info.value.sourcePackage
        val prefPkg = preferredPlayer()
        val selectedPkg = selectTargetMusicControllerPkg(
            sessions = musicControllers.map {
                it.packageName to LauncherNotificationListener.isPlayingState(it.playbackState?.state)
            },
            sourcePkg = statePkg,
            preferredPkg = prefPkg,
        )
        val target = selectedPkg?.let { pkg -> musicControllers.firstOrNull { it.packageName == pkg } }

        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (target != null) {
                val targetPlaying = LauncherNotificationListener.isPlayingState(target.playbackState?.state)
                if (!targetPlaying) {
                    pauseOtherMusicControllers(musicControllers, exceptPkg = target.packageName)
                    savePreferredPlayer(target.packageName)
                    runCatching { target.transportControls.play() }.onFailure {
                        dispatchKeyToController(target, KeyEvent.KEYCODE_MEDIA_PLAY)
                    }
                } else {
                    runCatching { target.transportControls.pause() }.onFailure {
                        dispatchKeyToController(target, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    }
                }
                return
            }

            // Нет активной MediaSession (например, после перезагрузки): пробуждаем строго
            // последний выбранный/игравший плеер через MediaBrowserService -> MEDIA_BUTTON.
            val fallbackPkg = statePkg ?: prefPkg ?: MUSIC_PLAYERS.firstOrNull {
                context.packageManager.getLaunchIntentForPackage(it) != null
            } ?: return
            wakePlayer(fallbackPkg, openIfUnavailable = true)
            return
        }

        if (target != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> runCatching { target.transportControls.skipToNext() }
                    .onFailure { dispatchKeyToController(target, keyCode) }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> runCatching { target.transportControls.skipToPrevious() }
                    .onFailure { dispatchKeyToController(target, keyCode) }
                else -> dispatchKeyToController(target, keyCode)
            }
            return
        }

        val fallbackPkg = statePkg ?: prefPkg ?: return
        dispatchMediaButtonToPackage(fallbackPkg, keyCode)
    }

    /**
     * Пробуждает холодный плеер после перезагрузки: сначала через штатный `MediaBrowserService`
     * (`transportControls.play()`, без открытия UI поверх экрана), затем fallback на `MEDIA_BUTTON`
     * / Poweramp API и при отсутствии обоих — запуск Activity.
     */
    private fun wakePlayer(pkg: String, openIfUnavailable: Boolean) {
        cancelWakeBrowser()
        savePreferredPlayer(pkg)

        val browserService = resolveMediaBrowserService(pkg)
        if (browserService != null) {
            UiUtils.toast(context, "Запуск ${appLabel(pkg)}…")
            var handled = false
            val browser = MediaBrowser(
                context,
                browserService,
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        if (handled) return
                        handled = true
                        wakeJob?.cancel()
                        val current = wakeBrowser ?: return
                        runCatching {
                            val controller = MediaController(context, current.sessionToken)
                            controller.transportControls.play()
                        }.onFailure {
                            sendLegacyWakeFallback(pkg, openIfUnavailable)
                        }
                        wakeJob = scope.launch {
                            delay(2_500L)
                            cancelWakeBrowser()
                        }
                    }

                    override fun onConnectionFailed() {
                        if (handled) return
                        handled = true
                        cancelWakeBrowser()
                        sendLegacyWakeFallback(pkg, openIfUnavailable)
                    }

                    override fun onConnectionSuspended() {
                        if (handled) return
                        handled = true
                        cancelWakeBrowser()
                    }
                },
                null,
            )
            wakeBrowser = browser
            val started = runCatching {
                browser.connect()
                true
            }.getOrDefault(false)
            if (started) {
                wakeJob = scope.launch {
                    delay(4_000L)
                    if (!handled) {
                        handled = true
                        cancelWakeBrowser()
                        sendLegacyWakeFallback(pkg, openIfUnavailable)
                    }
                }
                return
            }
            cancelWakeBrowser()
        }

        val woke = sendLegacyWakeFallback(pkg, openIfUnavailable)
        if (woke) {
            UiUtils.toast(context, "Запуск ${appLabel(pkg)}…")
        }
    }

    private fun resolveMediaBrowserService(pkg: String): ComponentName? {
        val probe = Intent("android.media.browse.MediaBrowserService").setPackage(pkg)
        val services = runCatching { context.packageManager.queryIntentServices(probe, 0) }
            .getOrDefault(emptyList())
        val info = services.firstOrNull()?.serviceInfo ?: return null
        return ComponentName(info.packageName, info.name)
    }

    private fun sendLegacyWakeFallback(pkg: String, openIfUnavailable: Boolean): Boolean {
        val woke = dispatchMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY)
        val isPoweramp = pkg.startsWith("com.maxmpz.audioplayer")
        if (isPoweramp) {
            runCatching {
                context.sendBroadcast(
                    Intent("com.maxmpz.audioplayer.API_COMMAND")
                        .setPackage(pkg)
                        .putExtra("cmd", 1)
                )
            }
        }
        if (!woke && !isPoweramp && openIfUnavailable) {
            UiUtils.openPackageOr(context, pkg, null, onExternalLaunch)
            return true
        }
        return woke || isPoweramp
    }

    private fun appLabel(pkg: String): String {
        AppCatalogLoader.cachedLabel(pkg)?.let { return it }
        return runCatching {
            val ai = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)
    }

    private fun dispatchMediaButtonToPackage(pkg: String, keyCode: Int): Boolean {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
        val receivers = pm.queryBroadcastReceivers(probe, 0)
        if (receivers.isEmpty()) return false
        for (ri in receivers) {
            val component = ComponentName(pkg, ri.activityInfo.name)
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val mediaIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setComponent(component)
                    putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode))
                }
                runCatching { context.sendBroadcast(mediaIntent) }
            }
        }
        return true
    }

    private fun pauseOtherMusicControllers(controllers: List<MediaController>, exceptPkg: String?) {
        for (c in controllers) {
            if (exceptPkg != null && c.packageName == exceptPkg) continue
            if (LauncherNotificationListener.isPlayingState(c.playbackState?.state)) {
                runCatching { c.transportControls.pause() }.onFailure {
                    dispatchKeyToController(c, KeyEvent.KEYCODE_MEDIA_PAUSE)
                }
            }
        }
    }

    private fun dispatchKeyToController(controller: MediaController, keyCode: Int) {
        runCatching {
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }
}
