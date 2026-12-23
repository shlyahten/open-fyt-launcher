package com.android.launcher9

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/** Общие UI-хелперы для делегатов главного экрана. */
object UiUtils {

    private var hookHostRef: WeakReference<Activity>? = null
    private var pipHideHook: (() -> Unit)? = null
    private var pipRestoreHook: (() -> Unit)? = null

    fun setPipModalHooks(host: Activity, onHide: () -> Unit, onRestore: () -> Unit) {
        hookHostRef = WeakReference(host)
        pipHideHook = onHide
        pipRestoreHook = onRestore
    }

    fun clearPipModalHooks(host: Activity) {
        if (hookHostRef?.get() === host || hookHostRef?.get() == null) {
            hookHostRef = null
            pipHideHook = null
            pipRestoreHook = null
        }
    }

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return cur as? Activity
    }

    fun showDialogSafely(dialog: AlertDialog, onDismiss: (() -> Unit)? = null): AlertDialog {
        val dialogHost = findActivity(dialog.context)
        val usePipHooks = dialogHost != null && hookHostRef?.get() === dialogHost
        if (usePipHooks) {
            pipHideHook?.invoke()
        }
        val palette = M3ThemeEngine.currentWallpaperPalette(dialog.context)
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dialog.context.resources.getDimension(R.dimen.corner_card)
                    setColor(palette.surfaceContainerHigh)
                }
            )
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(palette.primary)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(palette.primary)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(palette.primary)
        }
        dialog.setOnDismissListener {
            onDismiss?.invoke()
            if (usePipHooks) {
                pipRestoreHook?.invoke()
            }
        }
        dialog.show()
        return dialog
    }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /** Диалог выбора приложения с поиском, загрузкой каталога на `Dispatchers.IO` и `ListAdapter + DiffUtil`. */
    fun showAppPicker(context: Context, title: String, onPick: (String) -> Unit) {
        val palette = M3ThemeEngine.currentWallpaperPalette(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_app_picker, null)
        val tilSearch = view.findViewById<TextInputLayout>(R.id.tilAppPickerSearch)
        val etSearch = view.findViewById<TextInputEditText>(R.id.etAppPickerSearch)
        val rv = view.findViewById<RecyclerView>(R.id.rvAppPicker)

        tilSearch.boxBackgroundColor = palette.surfaceContainerHigh
        tilSearch.setStartIconTintList(ColorStateList.valueOf(palette.onSurfaceVariant))
        etSearch.setTextColor(palette.onSurface)
        etSearch.setHintTextColor(palette.onSurfaceVariant)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var dialogRef: AlertDialog? = null
        var allEntries: List<AppDrawerAdapter.AppEntry> = AppCatalogLoader.peekCached().orEmpty()

        val adapter = object : ListAdapter<AppDrawerAdapter.AppEntry, PickerHolder>(ENTRY_DIFF) {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickerHolder {
                val row = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_app_picker, parent, false)
                return PickerHolder(row)
            }

            override fun onBindViewHolder(holder: PickerHolder, position: Int) {
                val item = getItem(position)
                holder.iconJob?.cancel()
                holder.iconJob = null
                holder.label.text = item.label
                holder.label.setTextColor(palette.onSurface)
                holder.pkg.text = item.pkg
                holder.pkg.setTextColor(palette.onSurfaceVariant)
                holder.icon.tag = item.pkg
                val cachedIcon = ServiceLocator.icons.peek(item.pkg, 64)
                if (cachedIcon != null) {
                    holder.icon.setImageBitmap(cachedIcon)
                } else {
                    holder.icon.setImageDrawable(null)
                    holder.iconJob = scope.launch {
                        val bmp = ServiceLocator.icons.load(item.pkg, 64)
                        if (holder.icon.tag == item.pkg && bmp != null) {
                            holder.icon.setImageBitmap(bmp)
                        }
                    }
                }
                holder.itemView.setOnClickListener {
                    dialogRef?.dismiss()
                    onPick(item.pkg)
                }
            }

            override fun onViewRecycled(holder: PickerHolder) {
                holder.iconJob?.cancel()
                holder.iconJob = null
                holder.icon.tag = null
                holder.icon.setImageDrawable(null)
                super.onViewRecycled(holder)
            }
        }

        rv.layoutManager = LinearLayoutManager(context)
        rv.adapter = adapter
        if (allEntries.isNotEmpty()) {
            adapter.submitList(allEntries)
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.submitList(filterAppEntries(allEntries, s?.toString().orEmpty()))
            }
        })

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialogRef = dialog
        showDialogSafely(dialog, onDismiss = { scope.cancel() })

        scope.launch {
            val loaded = AppCatalogLoader.loadEntries(context)
            allEntries = loaded
            val filtered = filterAppEntries(loaded, etSearch.text?.toString().orEmpty())
            adapter.submitList(filtered)
        }
    }

    private class PickerHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.ivAppPickerIcon)
        val label: TextView = view.findViewById(R.id.tvAppPickerLabel)
        val pkg: TextView = view.findViewById(R.id.tvAppPickerPkg)
        var iconJob: Job? = null
    }

    private val ENTRY_DIFF = object : DiffUtil.ItemCallback<AppDrawerAdapter.AppEntry>() {
        override fun areItemsTheSame(
            oldItem: AppDrawerAdapter.AppEntry,
            newItem: AppDrawerAdapter.AppEntry,
        ): Boolean = oldItem.pkg == newItem.pkg

        override fun areContentsTheSame(
            oldItem: AppDrawerAdapter.AppEntry,
            newItem: AppDrawerAdapter.AppEntry,
        ): Boolean = oldItem == newItem
    }

    fun showAssignPipSlotDialog(context: Context, pkg: String) {
        val slots = listOf(
            PipSlots.Slot.MAP, PipSlots.Slot.DRIVE,
            PipSlots.Slot.LMT, PipSlots.Slot.DVR,
        )
        val labels = slots.map { "${it.label}: ${PipSlots.packageFor(context, it) ?: "—"}" }
            .toTypedArray()
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.menu_assign_pip))
            .setItems(labels) { _, which ->
                val slot = slots[which]
                PipSlots.setPackage(context, slot, pkg)
                if (slot == PipSlots.Slot.MAP) {
                    ServiceLocator.pip.setPipPackage(pkg)
                    ServiceLocator.source.setNaviPackage(pkg)
                }
                toast(context, "${slot.label} → $pkg")
            }
            .create()
        showDialogSafely(dialog)
    }

    fun openPackageOr(
        context: Context,
        pkg: String,
        fallback: Intent?,
        onExternalLaunch: () -> Unit,
    ) {
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: fallback
        if (launch == null) {
            toast(context, "Не найдено: $pkg")
            return
        }
        onExternalLaunch()
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
    }
}
