package com.android.launcher9

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.android.launcher9.databinding.ActivitySettingsBinding

/**
 * Настройки Launcher9 (Этап 12.2): PiP-пакеты по слотам, автозапуск PiP,
 * погода, экспорт/сброс дока. Хранение: PipSlots + SharedPreferences.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val pip = ServiceLocator.pip
        binding.etPipMain.setText(pip.pipPackage())
        binding.etSlotMap.setText(PipSlots.packageFor(this, PipSlots.Slot.MAP).orEmpty())
        binding.etSlotDrive.setText(PipSlots.packageFor(this, PipSlots.Slot.DRIVE).orEmpty())
        binding.etSlotLmt.setText(PipSlots.packageFor(this, PipSlots.Slot.LMT).orEmpty())
        binding.etSlotDvr.setText(PipSlots.packageFor(this, PipSlots.Slot.DVR).orEmpty())
        binding.cbAutoPip.isChecked = autoPipEnabled()
        binding.cbWeather.isChecked = isWeatherEnabled(this)
        refreshDockLabel()

        binding.btnApplyPip.setOnClickListener {
            val main = binding.etPipMain.text.toString().trim()
            if (main.isNotBlank() && installed(main)) pip.setPipPackage(main)
            else if (main.isNotBlank()) toast("Пакет не найден: $main")
            fun slot(edit: android.widget.EditText, kind: PipSlots.Slot) {
                val value = edit.text.toString().trim()
                if (value.isNotBlank()) {
                    if (installed(value)) PipSlots.setPackage(this, kind, value)
                    else toast("Пакет не найден: $value")
                }
            }
            slot(binding.etSlotMap, PipSlots.Slot.MAP)
            slot(binding.etSlotDrive, PipSlots.Slot.DRIVE)
            slot(binding.etSlotLmt, PipSlots.Slot.LMT)
            slot(binding.etSlotDvr, PipSlots.Slot.DVR)
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_AUTO_PIP, binding.cbAutoPip.isChecked)
                .putBoolean(KEY_WEATHER, binding.cbWeather.isChecked)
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
        const val KEY_WEATHER = "weather_enabled"

        fun isAutoPipEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_PIP, true)

        fun isWeatherEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_WEATHER, true)
    }
}
