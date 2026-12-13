package com.android.launcher9

import android.content.Context

/**
 * Слоты меню выбора источника PiP (`ll_menu_pip`: map/drive/lmt/dvr/pip).
 * Привязка пакет->слот хранится в SharedPreferences; по умолчанию:
 * map=ru.yandex.yandexnavi, drive=com.teyes.TeyesVision,
 * lmt=com.syu.car, dvr=com.syu.dvr. Слот `pip` пакета не имеет —
 * это показ/скрытие текущего MPIP-стека (setPinnedStackVisible).
 * Пользовательский выбор: long-press по слоту в меню PiP.
 */
object PipSlots {

    enum class Slot(val prefKey: String, val defaultPackage: String?, val label: String) {
        MAP("pip_slot_map", "ru.yandex.yandexnavi", "Карта"),
        DRIVE("pip_slot_drive", "com.teyes.carkit", "Drive"),
        DVR("pip_slot_dvr", "com.syu.rearcamera", "DVR"),
        LMT("pip_slot_lmt", "com.teyes.TeyesVision", "LMT"),
        PIP("pip_slot_pip", null, "PIP")
    }

    private const val PREFS = "pip_slots"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun packageFor(context: Context, slot: Slot): String? {
        if (slot.defaultPackage == null) return null
        return prefs(context).getString(slot.prefKey, slot.defaultPackage)
            ?: slot.defaultPackage
    }

    fun setPackage(context: Context, slot: Slot, pkg: String) {
        if (slot.defaultPackage == null) return
        prefs(context).edit().putString(slot.prefKey, pkg).apply()
    }

    /** Порядок цикла nextpip, снятый с ГУ: carkit → navi → TeyesVision → rearcamera. */
    private val CYCLE = listOf(Slot.DRIVE, Slot.MAP, Slot.LMT, Slot.DVR)

    /** Пакеты слотов в порядке цикла nextpip (без PIP-слота). */
    fun orderedPackages(context: Context): List<String> =
        CYCLE.mapNotNull { packageFor(context, it) }.distinct()
}
