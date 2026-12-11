package com.android.launcher9

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.android.launcher9.databinding.ActivityLauncherBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Главный экран аналога com.android.launcher8.
 * Геометрия — ANALYSIS.md §2.2; PiP — §3.2-3.3; медиа — §4.7.1; радио — §4.7.2.
 */
class LauncherActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLauncherBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val dockPackages = listOf(
        "com.syu.eq",
        "com.android.chrome",
        "com.android.vending",
        "app.revanced.android.youtube",
        "org.telegram.messenger"
    )

    private var currentArtPath: String? = null
    private var pipStackVisible = false
    private var pipReceiverRegistered = false

    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.let { PipCommandReceiver.handle(it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLauncherBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.cardMusic.clipToOutline = true
        android.util.Log.i(
            "Launcher9",
            "density=${resources.displayMetrics.density} dpi=${resources.displayMetrics.densityDpi} " +
                "px=${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} " +
                "cfgDpi=${resources.configuration.densityDpi}"
        )

        ServiceLocator.pip.init()
        bindViews()
        buildDock()
        startClock()
        observeMedia()
        observeRadio()
        observePipEvents()

        binding.pipContainer.post {
            ServiceLocator.pip.updateRectFrom(binding.pipContainer)
        }
        updatePipLabel(null)
    }

    override fun onResume() {
        super.onResume()
        ServiceLocator.pip.init()
        ServiceLocator.radio.start()
        registerPipReceiver()
        updatePipLabel(ServiceLocator.pip.pipPackage())
        binding.tvVolume.text = "🔊 ${currentVolume()}"
    }

    override fun onPause() {
        super.onPause()
        unregisterPipReceiver()
    }

    private fun registerPipReceiver() {
        if (pipReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(PipCommandReceiver.ACTION_PIPDIE)
            addAction(PipCommandReceiver.ACTION_NEXTPIP)
            addAction(PipCommandReceiver.ACTION_FULLSCREEN)
        }
        registerReceiver(pipReceiver, filter)
        pipReceiverRegistered = true
    }

    private fun unregisterPipReceiver() {
        if (!pipReceiverRegistered) return
        unregisterReceiver(pipReceiver)
        pipReceiverRegistered = false
    }

    override fun onDestroy() {
        super.onDestroy()
        ServiceLocator.radio.stop()
        scope.cancel()
    }

    @Deprecated("Home activity: back is disabled")
    override fun onBackPressed() {
        // HOME не должен закрываться по Back.
    }

    private fun bindViews() {
        binding.btnPip.setOnClickListener { togglePip() }
        binding.btnNavi.setOnClickListener { startPip() }
        binding.pipContainer.setOnClickListener { pipAreaClick() }

        binding.btnApps.setOnClickListener { showAppDrawer() }
        binding.btnSettings.setOnClickListener { openPackageOr("com.syu.settings", Intent(android.provider.Settings.ACTION_SETTINGS)) }

        binding.btnPrev.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        binding.btnPlay.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        binding.btnNext.setOnClickListener { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) }

        binding.btnBt.setOnClickListener { openPackageOr("com.syu.bt", null) }
        binding.btnCloud.setOnClickListener { openPackageOr("com.spotify.music", null) }

        binding.btnRadioPlay.setOnClickListener { ServiceLocator.radio.togglePower() }
        binding.btnRadioNext.setOnClickListener { ServiceLocator.radio.next() }
        binding.btnRadioOnline.setOnClickListener { openPackageOr("com.syu.onlineradio", null) }
    }

    private fun startClock() {
        scope.launch {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault())
            val date = SimpleDateFormat("EEE dd.MM", Locale("ru"))
            while (isActive) {
                val now = Date()
                binding.tvClock.text = time.format(now)
                binding.tvDate.text = date.format(now).uppercase(Locale("ru"))
                delay(1000L)
            }
        }
    }

    private fun observeMedia() {
        scope.launch {
            MediaState.info.collectLatest { info ->
                binding.tvTrack.text = info.title.ifBlank { "—" }
                binding.tvArtist.text = info.artist
                binding.btnPlay.setImageResource(
                    if (info.playing) R.drawable.ic_pause else R.drawable.ic_play
                )
                if (info.albumArtPath != currentArtPath) {
                    currentArtPath = info.albumArtPath
                    updateAlbumArt(info.albumArtPath)
                }
            }
        }
    }

    private fun updateAlbumArt(path: String?) {
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeAlbumArt(path) }
            if (bitmap != null) {
                binding.ivAlbum.setImageBitmap(bitmap)
                binding.ivAlbum.visibility = View.VISIBLE
            } else {
                binding.ivAlbum.setImageDrawable(null)
                binding.ivAlbum.visibility = View.GONE
            }
        }
    }

    private fun decodeAlbumArt(path: String?): Bitmap? {
        if (path.isNullOrBlank() || path.startsWith("http")) return null
        val file = File(path)
        if (!file.exists() || !file.canRead()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val target = (resources.displayMetrics.density * 288f).toInt()
            while (bounds.outWidth / sample > target * 2) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, options)
        } catch (t: Throwable) {
            null
        }
    }

    private fun observeRadio() {
        scope.launch {
            ServiceLocator.radio.state.collectLatest { state ->
                binding.tvFreq.text = ServiceLocator.radio.formatFrequency(state.frequency)
                binding.tvBand.text = ServiceLocator.radio.formatBand(state.band)
                binding.btnRadioPlay.text = if (state.powerOn) "⏸" else "▶"
            }
        }
    }

    private fun observePipEvents() {
        scope.launch {
            PipEvents.events.collectLatest { event ->
                when {
                    event.startsWith("pip:") -> {
                        pipStackVisible = true
                        updatePipLabel(event.removePrefix("pip:"))
                    }
                    event == "pipdie" || event == "pipnone" -> {
                        pipStackVisible = false
                        updatePipLabel(null)
                    }
                    event == "fullscreen" -> pipStackVisible = false
                }
            }
        }
    }

    private fun togglePip() {
        if (pipStackVisible) {
            val hidden = ServiceLocator.pip.setStackVisible(false)
            if (hidden) pipStackVisible = false
            toast(if (hidden) "PiP скрыт" else "Не удалось скрыть PiP")
        } else {
            startPip()
        }
    }

    private fun pipAreaClick() {
        if (pipStackVisible) {
            val ok = ServiceLocator.pip.startFullscreen()
            if (!ok) toast("PiP-приложение не установлено")
        } else {
            startPip()
        }
    }

    private fun startPip() {
        if (!ServiceLocator.pip.isInstalled()) {
            toast("Нет приложения для PiP: ${ServiceLocator.pip.pipPackage()}")
            return
        }
        ServiceLocator.pip.setStackVisible(true)
        if (!ServiceLocator.pip.startPip()) {
            toast("Не удалось открыть PiP")
        } else {
            pipStackVisible = true
            updatePipLabel(ServiceLocator.pip.pipPackage())
        }
    }

    private fun updatePipLabel(pkg: String?) {
        if (pkg == null) {
            binding.tvPipApp.text = getString(R.string.pip_idle)
            return
        }
        binding.tvPipApp.text = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (t: Throwable) {
            pkg
        }
    }

    private fun buildDock() {
        val pm = packageManager
        val iconPx = (resources.displayMetrics.density * 92.571f).toInt()
        val inflater = LayoutInflater.from(this)
        binding.appRow.removeAllViews()
        dockPackages.forEach { pkg ->
            val launch = pm.getLaunchIntentForPackage(pkg) ?: return@forEach
            val item = inflater.inflate(R.layout.item_dock_app, binding.appRow, false)
            val icon = item.findViewById<ImageView>(R.id.ivDockIcon)
            val label = item.findViewById<TextView>(R.id.tvDockLabel)
            label.text = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
            } catch (t: Throwable) {
                pkg
            }
            item.setOnClickListener {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
            }
            binding.appRow.addView(item)
            scope.launch {
                ServiceLocator.icons.load(pkg, iconPx)?.let { icon.setImageBitmap(it) }
            }
        }
    }

    private fun showAppDrawer() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
            .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
        if (activities.isEmpty()) return
        val labels = activities.map { it.loadLabel(pm).toString() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.apps)
            .setItems(labels) { _, which ->
                val pkg = activities[which].activityInfo.packageName
                pm.getLaunchIntentForPackage(pkg)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(it)
                }
            }
            .show()
    }

    private fun openPackageOr(pkg: String, fallback: Intent?) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: fallback
        if (launch == null) {
            toast("Не найдено: $pkg")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
    }

    private fun sendMediaKey(keyCode: Int) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun currentVolume(): Int {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val value = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (value * 7 + max / 2) / max.coerceAtLeast(1)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
