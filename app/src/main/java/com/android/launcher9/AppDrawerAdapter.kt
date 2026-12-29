package com.android.launcher9

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Список приложений App Drawer: RecyclerView + GridLayoutManager,
 * фильтрация по подстроке, иконки только через IconCache (8 МБ).
 * Тап — запуск; долгое нажатие — контекстное меню (обрабатывает Activity).
 *
 * Современный вариант: ListAdapter + DiffUtil (без notifyDataSetChanged).
 * Адаптер владеет собственным scope: shutdown() отменяет только его,
 * не затрагивая корутины Activity. Задача загрузки иконки хранится в Holder
 * и отменяется при переиспользовании / recycle, чтобы не показывать чужие иконки.
 */
class AppDrawerAdapter(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (View, AppEntry) -> Unit
) : ListAdapter<AppDrawerAdapter.AppEntry, AppDrawerAdapter.Holder>(DIFF) {

    data class AppEntry(val pkg: String, val label: String)

    private var all: List<AppEntry> = emptyList()
    private var themePalette: M3ColorPalette? = null

    @SuppressLint("NotifyDataSetChanged")
    fun updateThemePalette(palette: M3ColorPalette) {
        val changed = themePalette?.onSurface != palette.onSurface
        themePalette = palette
        if (changed) notifyDataSetChanged()
    }

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.ivDrawerIcon)
        val label: TextView = view.findViewById(R.id.tvDrawerLabel)
        var iconJob: Job? = null
    }

    fun setEntries(entries: List<AppEntry>) {
        all = entries
        submitList(entries)
    }

    fun filter(query: String) {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) all else all.filter {
            it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q)
        }
        submitList(filtered)
    }

    /** Освободить ресурсы адаптера (отменить все корутины загрузки иконок). */
    fun shutdown() {
        scope.cancel()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_app_drawer, parent, false)
        UiScale.scaleViewTree(parent.context, view)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = getItem(position)
        holder.iconJob?.cancel()
        holder.label.text = entry.label
        val p = themePalette
        if (p != null) {
            M3ThemeEngine.applyAppIconStyle(holder.icon, holder.label, themed = false, p)
        } else {
            holder.icon.setPadding(0, 0, 0, 0)
            holder.icon.background = null
            holder.icon.clearColorFilter()
        }
        holder.icon.setImageDrawable(null)
        holder.icon.tag = entry.pkg
        holder.itemView.setOnClickListener { onClick(entry) }
        holder.itemView.setOnLongClickListener {
            onLongClick(holder.itemView, entry)
            true
        }
        val context = holder.itemView.context
        holder.iconJob = scope.launch {
            val sizePx = UiScale.dimPx(context, R.dimen.icon_size)
            val bitmap = ServiceLocator.icons.load(entry.pkg, sizePx)
            if (holder.icon.tag == entry.pkg && bitmap != null) {
                holder.icon.setImageBitmap(bitmap)
            }
        }
    }

    override fun onViewRecycled(holder: Holder) {
        // Сбрасываем тег и отменяем загрузку иконки для освобождаемого ViewHolder.
        holder.iconJob?.cancel()
        holder.iconJob = null
        holder.icon.tag = null
        holder.icon.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<AppEntry>() {
            override fun areItemsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
                oldItem.pkg == newItem.pkg

            override fun areContentsTheSame(oldItem: AppEntry, newItem: AppEntry): Boolean =
                oldItem == newItem
        }
    }
}
