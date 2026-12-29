package com.android.launcher9

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.android.launcher9.databinding.ActivitySettingsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Настройки Launcher9 (Этап 12.2): PiP-пакеты по слотам, автозапуск PiP,
 * экспорт/сброс дока. Хранение: PipSlots + SharedPreferences.
 */
class SettingsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        UiScale.scaleViewTree(this, binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val palette = M3ThemeEngine.currentWallpaperPalette(this)
        window.statusBarColor = palette.surface
        M3ThemeEngine.applySettingsTheme(binding, palette)

        val pip = ServiceLocator.pip
        binding.etPipMain.setText(pip.navigationPackage())
        binding.etSlotMap.setText(PipSlots.packageFor(this, PipSlots.Slot.MAP).orEmpty())
        binding.etSlotDrive.setText(PipSlots.packageFor(this, PipSlots.Slot.DRIVE).orEmpty())
        binding.etSlotLmt.setText(PipSlots.packageFor(this, PipSlots.Slot.LMT).orEmpty())
        binding.etSlotDvr.setText(PipSlots.packageFor(this, PipSlots.Slot.DVR).orEmpty())
        binding.cbAutoPip.isChecked = autoPipEnabled()
        binding.cbDrawerThemedIcons.isChecked = M3ThemeEngine.isDrawerThemedIconsEnabled(this)
        binding.cbDrawerThemedIcons.setOnCheckedChangeListener { _, isChecked ->
            M3ThemeEngine.setDrawerThemedIconsEnabled(this, isChecked)
        }
        bindTopBarToggle(binding.cbShowCpuTemp, KEY_TOPBAR_CPU_TEMP)
        bindTopBarToggle(binding.cbShowRamSwap, KEY_TOPBAR_RAM_SWAP)
        bindTopBarToggle(binding.cbShowVoltage, KEY_TOPBAR_VOLTAGE)
        bindVoltageOffsetControl()
        bindTopBarToggle(binding.cbShowGps, KEY_TOPBAR_GPS)
        bindTopBarToggle(binding.cbShowWifi, KEY_TOPBAR_WIFI)
        bindTopBarToggle(binding.cbShowVpn, KEY_TOPBAR_VPN)
        bindTopBarToggle(binding.cbShowBt, KEY_TOPBAR_BT)
        bindTopBarToggle(binding.cbShowBtBattery, KEY_TOPBAR_BT_BATTERY)
        refreshDockLabel()
        bindUpdatesSection()
        bindSwitchLauncherSection()

        binding.btnPickPipMain.setOnClickListener {
            UiUtils.showAppPicker(this, getString(R.string.settings_pip_main)) { picked ->
                binding.etPipMain.setText(picked)
                binding.etSlotMap.setText(picked)
                applyUnifiedNavigationPackage(picked)
                toast("Навигатор: $picked")
            }
        }

        binding.btnApplyPip.setOnClickListener {
            val main = binding.etPipMain.text.toString().trim()
            if (main.isNotBlank()) {
                if (installed(main)) {
                    applyUnifiedNavigationPackage(main)
                    if (binding.etSlotMap.text.toString().trim().isBlank()) {
                        binding.etSlotMap.setText(main)
                    }
                } else {
                    toast("Пакет не найден: $main")
                }
            }
            fun slot(edit: android.widget.EditText, kind: PipSlots.Slot) {
                val value = edit.text.toString().trim()
                if (value.isNotBlank()) {
                    if (installed(value)) {
                        PipSlots.setPackage(this, kind, value)
                        if (kind == PipSlots.Slot.MAP) {
                            ServiceLocator.source.setNaviPackage(value)
                        }
                    } else {
                        toast("Пакет не найден: $value")
                    }
                }
            }
            slot(binding.etSlotMap, PipSlots.Slot.MAP)
            slot(binding.etSlotDrive, PipSlots.Slot.DRIVE)
            slot(binding.etSlotLmt, PipSlots.Slot.LMT)
            slot(binding.etSlotDvr, PipSlots.Slot.DVR)
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_AUTO_PIP, binding.cbAutoPip.isChecked)
                .apply()
            toast("Сохранено")
        }

        binding.btnDockExport.setOnClickListener {
            val config = DockPrefs.exportConfig(this)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("launcher9-dock", config))
            toast("Конфигурация дока скопирована")
        }

        binding.btnDockReset.setOnClickListener {
            DockPrefs.reset(this)
            refreshDockLabel()
            toast("Док сброшен к стандартному набору")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun bindUpdatesSection() {
        binding.tvUpdateStatus.text = getString(
            R.string.settings_update_current_version,
            AppUpdater.currentVersionName(this),
        )
        binding.cbAutoUpdate.isChecked = AppUpdater.isAutoUpdateEnabled(this)
        binding.cbAutoUpdate.setOnCheckedChangeListener { _, isChecked ->
            AppUpdater.setAutoUpdateEnabled(this, isChecked)
        }
        binding.btnCheckUpdates.setOnClickListener {
            binding.btnCheckUpdates.isEnabled = false
            binding.tvUpdateStatus.text = getString(R.string.settings_checking_updates)
            scope.launch {
                try {
                    when (val result = AppUpdater.checkForUpdate(this@SettingsActivity, force = true)) {
                        is AppUpdater.CheckResult.UpdateAvailable -> {
                            binding.tvUpdateStatus.text = getString(
                                R.string.settings_update_available,
                                result.release.version,
                            )
                            AppUpdater.showUpdateDialog(this@SettingsActivity, scope, result.release)
                        }
                        is AppUpdater.CheckResult.UpToDate -> {
                            binding.tvUpdateStatus.text = getString(
                                R.string.settings_update_up_to_date,
                                result.currentVersion,
                            )
                        }
                        is AppUpdater.CheckResult.NoApkAsset -> {
                            binding.tvUpdateStatus.text = getString(
                                R.string.settings_update_no_apk,
                                result.tagName,
                            )
                        }
                        is AppUpdater.CheckResult.Error -> {
                            binding.tvUpdateStatus.text = getString(
                                R.string.settings_update_error,
                                result.message,
                            )
                        }
                    }
                } finally {
                    binding.btnCheckUpdates.isEnabled = true
                }
            }
        }
    }

    private fun bindSwitchLauncherSection() {
        binding.btnSwitchLauncher.setOnClickListener {
            val apps = HomeSwitcher.listOtherHomeApps(this)
            when {
                apps.isEmpty() -> toast(getString(R.string.settings_switch_launcher_none))
                apps.size == 1 -> confirmSwitchLauncher(apps[0])
                else -> {
                    val labels = apps.map { "${it.label}\n${it.component.packageName}" }.toTypedArray()
                    val dialog = MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.settings_switch_launcher_choose)
                        .setItems(labels) { _, which ->
                            HomeSwitcher.switchToHome(this, apps[which].component) { finish() }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .create()
                    UiUtils.showDialogSafely(dialog)
                }
            }
        }
    }

    private fun confirmSwitchLauncher(target: HomeSwitcher.HomeApp) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.settings_switch_launcher_confirm_title, target.label))
            .setMessage(getString(R.string.settings_switch_launcher_confirm_msg, target.component.packageName))
            .setPositiveButton(R.string.settings_switch_launcher_action) { _, _ ->
                HomeSwitcher.switchToHome(this, target.component) { finish() }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    private fun applyUnifiedNavigationPackage(pkg: String) {
        ServiceLocator.pip.setPipPackage(pkg)
        PipSlots.setPackage(this, PipSlots.Slot.MAP, pkg)
        ServiceLocator.source.setNaviPackage(pkg)
    }

    private fun bindTopBarToggle(
        switch: com.google.android.material.materialswitch.MaterialSwitch,
        key: String,
    ) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        switch.isChecked = prefs.getBoolean(key, true)
        switch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(key, isChecked).apply()
        }
    }

    private fun bindVoltageOffsetControl() {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var offset = prefs.getInt(KEY_TOPBAR_VOLTAGE_OFFSET_TENTHS, DEFAULT_VOLTAGE_OFFSET_TENTHS)
            .coerceIn(-30, 30)
        fun render() {
            val sign = if (offset > 0) "+" else ""
            binding.tvVoltOffsetValue.text = String.format(java.util.Locale.US, "%s%.1fV", sign, offset / 10f)
        }
        render()
        binding.btnVoltOffsetMinus.setOnClickListener {
            if (offset > -30) {
                offset--
                prefs.edit().putInt(KEY_TOPBAR_VOLTAGE_OFFSET_TENTHS, offset).apply()
                render()
            }
        }
        binding.btnVoltOffsetPlus.setOnClickListener {
            if (offset < 30) {
                offset++
                prefs.edit().putInt(KEY_TOPBAR_VOLTAGE_OFFSET_TENTHS, offset).apply()
                render()
            }
        }
    }

    private fun refreshDockLabel() {
        binding.tvDockCurrent.text = DockPrefs.load(this).joinToString("\n")
    }

    private fun autoPipEnabled(): Boolean =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_PIP, true)

    private fun installed(pkg: String): Boolean =
        runCatching { packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val PREFS = "launcher9_settings"
        const val KEY_AUTO_PIP = "autopip_on_home"
        const val KEY_TOPBAR_CPU_TEMP = "topbar_show_cpu_temp"
        const val KEY_TOPBAR_RAM_SWAP = "topbar_show_ram_swap"
        const val KEY_TOPBAR_VOLTAGE = "topbar_show_voltage"
        const val KEY_TOPBAR_VOLTAGE_OFFSET_TENTHS = "topbar_voltage_offset_tenths"
        const val DEFAULT_VOLTAGE_OFFSET_TENTHS = 4
        const val KEY_TOPBAR_GPS = "topbar_show_gps"
        const val KEY_TOPBAR_WIFI = "topbar_show_wifi"
        const val KEY_TOPBAR_VPN = "topbar_show_vpn"
        const val KEY_TOPBAR_BT = "topbar_show_bt"
        const val KEY_TOPBAR_BT_BATTERY = "topbar_show_bt_battery"

        fun isAutoPipEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_PIP, true)

        fun isTopBarItemEnabled(context: Context, key: String): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(key, true)

        fun voltageOffsetTenths(context: Context): Int =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_TOPBAR_VOLTAGE_OFFSET_TENTHS, DEFAULT_VOLTAGE_OFFSET_TENTHS)
                .coerceIn(-30, 30)
    }
}
