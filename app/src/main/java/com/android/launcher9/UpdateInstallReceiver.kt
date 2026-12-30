package com.android.launcher9

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/**
 * Приёмник результата `PackageInstaller.Session` для автообновления `Launcher9`.
 * Работает без `FileProvider`, что критично для `android:sharedUserId="android.uid.system"` (`uid=1000`).
 */
class UpdateInstallReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "UpdateInstall"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }.onFailure {
                        Log.w(TAG, "Failed to launch install confirmation", it)
                        UiUtils.toast(context, context.getString(R.string.update_error_fmt, it.message ?: "confirm"))
                    }
                } else {
                    Log.w(TAG, "STATUS_PENDING_USER_ACTION without EXTRA_INTENT")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "Update installed successfully")
                AppUpdater.cleanupOldApks(context)
            }
            else -> {
                Log.w(TAG, "Update install failed: status=$status msg=$message")
                AppUpdater.cleanupOldApks(context)
                val detail = message.ifBlank { "code $status" }
                UiUtils.toast(context, context.getString(R.string.update_error_fmt, detail))
            }
        }
    }
}
