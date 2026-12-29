package com.android.launcher9

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher9.databinding.ActivityMainBinding
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Делегат нижней панели выбора статических обоев (`mainBinding.wallpaperPanel`).
 * Использует `ListAdapter + DiffUtil` (без `notifyDataSetChanged`) и асинхронное
 * применение обоев через [WallpaperStore.applyAsync].
 */
class WallpaperPickerDelegate(
    private val context: Context,
    private val mainBinding: ActivityMainBinding,
    private val scope: CoroutineScope,
    private val onHidePipForModal: () -> Unit,
    private val onRestorePipAfterModal: () -> Unit,
    private val onWallpaperChanged: () -> Unit,
) {
    private data class PresetItem(
        val preset: WallpaperStore.Preset,
        val selected: Boolean,
        val activeBorderColor: Int,
    )

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val card: MaterialCardView = view as MaterialCardView
        val bg: View = view.findViewById(R.id.viewPresetBg)
        val title: TextView = view.findViewById(R.id.tvPresetTitle)
    }

    private val adapter = object : ListAdapter<PresetItem, Holder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val item = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_wallpaper_preset, parent, false)
            UiScale.scaleViewTree(parent.context, item)
            return Holder(item)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = getItem(position)
            holder.bg.background = WallpaperStore.makePresetDrawable(item.preset)
            holder.title.text = item.preset.title
            holder.card.strokeColor = if (item.selected) item.activeBorderColor else Color.TRANSPARENT
            holder.card.strokeWidth = if (item.selected) 4 else 0
            holder.card.setOnClickListener {
                WallpaperStore.selectPreset(context, item.preset.id)
                scope.launch {
                    WallpaperStore.applyAsync(context, mainBinding.mainRoot)
                }
                onWallpaperChanged()
                submitPresets()
            }
        }
    }

    private var recyclerInitialized = false

    fun isVisible(): Boolean = mainBinding.wallpaperPanel.isVisible

    fun show() {
        if (!recyclerInitialized) {
            mainBinding.rvWallpaperBar.layoutManager =
                LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            mainBinding.rvWallpaperBar.adapter = adapter
            recyclerInitialized = true
        }
        submitPresets()
        onHidePipForModal()
        mainBinding.wallpaperPanel.bringToFront()
        mainBinding.wallpaperPanel.isVisible = true
    }

    fun hide() {
        if (!mainBinding.wallpaperPanel.isVisible) return
        mainBinding.wallpaperPanel.isVisible = false
        onRestorePipAfterModal()
    }

    private fun submitPresets() {
        val selectedId = WallpaperStore.currentSelection(context)
        val activeBorder = M3ThemeEngine.currentWallpaperPalette(context).primary
        adapter.submitList(
            WallpaperStore.PRESETS.map { preset ->
                PresetItem(
                    preset = preset,
                    selected = preset.id == selectedId,
                    activeBorderColor = activeBorder,
                )
            }
        )
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<PresetItem>() {
            override fun areItemsTheSame(oldItem: PresetItem, newItem: PresetItem): Boolean =
                oldItem.preset.id == newItem.preset.id

            override fun areContentsTheSame(oldItem: PresetItem, newItem: PresetItem): Boolean =
                oldItem.selected == newItem.selected &&
                    oldItem.activeBorderColor == newItem.activeBorderColor &&
                    oldItem.preset.title == newItem.preset.title
        }
    }
}
