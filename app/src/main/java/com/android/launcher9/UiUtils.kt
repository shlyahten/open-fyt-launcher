package com.android.launcher9

import android.annotation.SuppressLint
import android.content.Context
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
import androidx.recyclerview.widget.LinearLayoutManager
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
import java.util.Locale

/** Общие UI-хелперы для делегатов главного экрана. */
object UiUtils {

    private var pipHideHook: (() -> Unit)? = null
    private var pipRestoreHook: (() -> Unit)? = null

    private data class AppChoice(val pkg: String, val label: String)

    fun setPipModalHooks(onHide: () -> Unit, onRestore: () -> Unit) {
        pipHideHook = onHide
        pipRestoreHook = onRestore
    }

    fun showDialogSafely(dialog: AlertDialog, onDismiss: (() -> Unit)? = null): AlertDialog {
        pipHideHook?.invoke()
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
            pipRestoreHook?.invoke()
        }
        dialog.show()
        return dialog
    }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /** Диалог выбора приложения с поиском и иконками через IconCache. */
    fun showAppPicker(context: Context, title: String, onPick: (String) -> Unit) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val allEntries = pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map {
                AppChoice(
                    pkg = it.activityInfo.packageName,
                    label = it.loadLabel(pm).toString(),
                )
            }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
        if (allEntries.isEmpty()) return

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

        val adapter = object : RecyclerView.Adapter<PickerHolder>() {
            private var items: List<AppChoice> = allEntries

            @SuppressLint("NotifyDataSetChanged")
            fun filter(query: String) {
                val q = query.trim().lowercase(Locale.getDefault())
                items = if (q.isEmpty()) {
                    allEntries
                } else {
                    allEntries.filter {
                        it.label.lowercase(Locale.getDefault()).contains(q) ||
                            it.pkg.lowercase(Locale.getDefault()).contains(q)
                    }
                }
                notifyDataSetChanged()
            }

            override fun getItemCount(): Int = items.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickerHolder {
                val row = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_app_picker, parent, false)
                return PickerHolder(row)
            }

            override fun onBindViewHolder(holder: PickerHolder, position: Int) {
                val item = items[position]
                holder.iconJob?.cancel()
                holder.label.text = item.label
                holder.label.setTextColor(palette.onSurface)
                holder.pkg.text = item.pkg
                holder.pkg.setTextColor(palette.onSurfaceVariant)
                holder.icon.setImageDrawable(null)
                holder.icon.tag = item.pkg
                holder.iconJob = scope.launch {
                    val bmp = ServiceLocator.icons.load(item.pkg, 64)
                    if (holder.icon.tag == item.pkg && bmp != null) {
                        holder.icon.setImageBitmap(bmp)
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
            }
        }

        rv.layoutManager = LinearLayoutManager(context)
        rv.adapter = adapter
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty())
            }
        })

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialogRef = dialog
        showDialogSafely(dialog, onDismiss = { scope.cancel() })
    }

    private class PickerHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.ivAppPickerIcon)
        val label: TextView = view.findViewById(R.id.tvAppPickerLabel)
        val pkg: TextView = view.findViewById(R.id.tvAppPickerPkg)
        var iconJob: Job? = null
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
