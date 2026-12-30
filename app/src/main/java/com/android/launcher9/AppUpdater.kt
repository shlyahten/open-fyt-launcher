package com.android.launcher9

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Автообновление Launcher9 через GitHub Releases (`shlyahten/open-fyt-launcher`).
 * Без сторонних зависимостей: `HttpURLConnection` + `org.json` + `PackageInstaller.Session`.
 * Перед установкой проверяются `packageName` и SHA-256 подписи APK.
 */
object AppUpdater {

    private const val TAG = "AppUpdater"
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/shlyahten/open-fyt-launcher/releases/latest"
    private const val PREFS = "launcher9_updater"
    private const val KEY_AUTO_UPDATE = "auto_update_enabled"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_SKIPPED_VERSION = "skipped_version"
    private const val CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_APK_BYTES = 64L * 1024L * 1024L
    private const val UPDATES_DIR = "updates"
    private const val UPDATE_APK_NAME = "Launcher9-update.apk"

    data class ReleaseInfo(
        val version: String,
        val tagName: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val apkSizeBytes: Long,
    )

    sealed interface CheckResult {
        data class UpdateAvailable(val release: ReleaseInfo) : CheckResult
        data class UpToDate(val currentVersion: String) : CheckResult
        data class NoApkAsset(val tagName: String) : CheckResult
        data class Error(val message: String) : CheckResult
    }

    fun isAutoUpdateEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_UPDATE, enabled)
            .apply()
    }

    fun currentVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("0.0.0").ifBlank { "0.0.0" }

    fun shouldAutoCheck(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isAutoUpdateEnabled(context)) return false
        val lastCheck = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_MS, 0L)
        return nowMs - lastCheck >= CHECK_INTERVAL_MS
    }

    fun skipVersion(context: Context, version: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SKIPPED_VERSION, normalizeVersion(version))
            .apply()
    }

    fun cleanupOldApks(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, UPDATES_DIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    suspend fun checkForUpdate(context: Context, force: Boolean): CheckResult {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force && !shouldAutoCheck(context)) {
            return CheckResult.UpToDate(currentVersionName(context))
        }
        val localVersion = currentVersionName(context)
        val result = withContext(Dispatchers.IO) {
            fetchLatestRelease(localVersion)
        }
        if (result is CheckResult.UpdateAvailable || result is CheckResult.UpToDate) {
            prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
        }
        if (!force && result is CheckResult.UpdateAvailable) {
            val skipped = prefs.getString(KEY_SKIPPED_VERSION, null)
            if (skipped != null && skipped == normalizeVersion(result.release.version)) {
                return CheckResult.UpToDate(localVersion)
            }
        }
        return result
    }

    private fun fetchLatestRelease(localVersion: String): CheckResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "open-fyt-launcher/$localVersion")
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return CheckResult.Error("HTTP $code")
            }
            val body = conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_JSON_BYTES) break
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
            val release = parseReleaseJson(body)
                ?: run {
                    val tag = runCatching { JSONObject(body).optString("tag_name") }.getOrDefault("")
                    return if (tag.isNotBlank()) CheckResult.NoApkAsset(tag)
                    else CheckResult.Error("Некорректный ответ GitHub")
                }
            if (isNewerVersion(release.version, localVersion)) {
                CheckResult.UpdateAvailable(release)
            } else {
                CheckResult.UpToDate(localVersion)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Update check failed", t)
            CheckResult.Error(t.message ?: t.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    fun showUpdateDialog(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        release: ReleaseInfo,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val sizeText = if (release.apkSizeBytes > 0L) {
            String.format(Locale.US, " (%.1f МБ)", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        val notes = release.notes.trim().take(600).ifBlank {
            activity.getString(R.string.update_no_notes)
        }
        val msg = activity.getString(R.string.update_available_message, release.version, sizeText, notes)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_available_title, release.version))
            .setMessage(msg)
            .setPositiveButton(R.string.update_action_install) { _, _ ->
                downloadAndPromptInstall(activity, scope, release)
            }
            .setNegativeButton(R.string.update_action_later, null)
            .setNeutralButton(R.string.update_action_skip) { _, _ ->
                skipVersion(activity, release.version)
            }
            .create()
        UiUtils.showDialogSafely(dialog)
    }

    private fun downloadAndPromptInstall(
        activity: AppCompatActivity,
        scope: CoroutineScope,
        release: ReleaseInfo,
    ) {
        var downloadJob: Job? = null
        val progressDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_downloading_title, release.version))
            .setMessage("0%")
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                downloadJob?.cancel()
            }
            .create()
        UiUtils.showDialogSafely(progressDialog)

        downloadJob = scope.launch {
            val appCtx = activity.applicationContext
            val outDir = File(appCtx.cacheDir, UPDATES_DIR)
            val targetApk = File(outDir, UPDATE_APK_NAME)
            var lastPct = -1
            val downloadErr = withContext(Dispatchers.IO) {
                downloadApk(release, outDir, targetApk) { downloaded, total ->
                    if (total > 0L) {
                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            val text = String.format(
                                Locale.US,
                                "%d%% (%.1f / %.1f МБ)",
                                pct,
                                downloaded / (1024f * 1024f),
                                total / (1024f * 1024f),
                            )
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed && progressDialog.isShowing) {
                                    progressDialog.setMessage(text)
                                }
                            }
                        }
                    }
                }
            }
            if (progressDialog.isShowing) {
                runCatching { progressDialog.dismiss() }
            }
            if (downloadErr != null) {
                runCatching { targetApk.delete() }
                UiUtils.toast(activity, activity.getString(R.string.update_error_fmt, downloadErr))
                return@launch
            }
            val verifyErr = withContext(Dispatchers.IO) {
                verifyApkPackageAndSignature(appCtx, targetApk)
            }
            if (verifyErr != null) {
                runCatching { targetApk.delete() }
                UiUtils.toast(activity, verifyErr)
                return@launch
            }
            val installErr = withContext(Dispatchers.IO) {
                commitPackageInstallerSession(appCtx, targetApk)
            }
            if (installErr != null) {
                runCatching { targetApk.delete() }
                UiUtils.toast(activity, activity.getString(R.string.update_error_fmt, installErr))
            }
        }
    }

    private suspend fun downloadApk(
        release: ReleaseInfo,
        outDir: File,
        targetApk: File,
        onProgress: (Long, Long) -> Unit,
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            outDir.mkdirs()
            if (targetApk.exists()) targetApk.delete()
            var currentUrl = release.apkUrl
            var redirects = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "open-fyt-launcher")
                }
                val code = conn.responseCode
                if (code in 300..399 && redirects < 5) {
                    val loc = conn.getHeaderField("Location") ?: return "Пустой редирект"
                    conn.disconnect()
                    currentUrl = loc
                    redirects++
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    return "HTTP $code"
                }
                break
            }
            val activeConn = conn ?: return "Нет соединения"
            val totalBytes = activeConn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (totalBytes > MAX_APK_BYTES) return "Файл слишком большой"
            var downloaded = 0L
            activeConn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(targetApk)).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES) return "Превышен лимит размера APK"
                        output.write(buf, 0, n)
                        onProgress(downloaded, totalBytes)
                    }
                    output.flush()
                }
            }
            if (downloaded == 0L) "Пустой файл APK" else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "APK download failed", t)
            t.message ?: t.javaClass.simpleName
        } finally {
            conn?.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkPackageAndSignature(context: Context, apkFile: File): String? {
        return runCatching {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
                ?: return@runCatching "Повреждённый APK"
            if (archive.packageName != context.packageName) {
                return@runCatching "Неверный пакет: ${archive.packageName}"
            }
            val installed = pm.getPackageInfo(context.packageName, flags)
            var expectedDigests = extractCertDigests(installed)
            var archiveDigests = extractCertDigests(archive)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (expectedDigests.isEmpty()) {
                    expectedDigests = extractCertDigests(
                        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                    )
                }
                if (archiveDigests.isEmpty()) {
                    val legacyArchive = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                    if (legacyArchive != null) {
                        archiveDigests = extractCertDigests(legacyArchive)
                    }
                }
            }
            if (expectedDigests.isEmpty() || archiveDigests.isEmpty()) {
                val hasSigningInfo = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    archive.signingInfo != null
                Log.w(
                    TAG,
                    "Signature unavailable: expected=${expectedDigests.size} archive=${archiveDigests.size} " +
                        "archSI=$hasSigningInfo archSigs=${archive.signatures?.size ?: -1}",
                )
                return@runCatching "Не удалось прочитать подпись APK"
            }
            if (expectedDigests.intersect(archiveDigests).isEmpty()) {
                Log.w(TAG, "Signature mismatch: expected=$expectedDigests archive=$archiveDigests")
                return@runCatching "Подпись APK не совпадает с установленным приложением"
            }
            null
        }.getOrElse {
            Log.w(TAG, "APK verify failed", it)
            "Ошибка проверки APK"
        }
    }

    @Suppress("DEPRECATION")
    private fun extractCertDigests(info: android.content.pm.PackageInfo): Set<String> {
        val md = MessageDigest.getInstance("SHA-256")
        val digests = LinkedHashSet<String>()
        fun addAll(sigs: Array<android.content.pm.Signature>?) {
            sigs?.forEach { sig ->
                digests += md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo
            if (si != null) {
                addAll(si.apkContentsSigners)
                addAll(si.signingCertificateHistory)
            }
        }
        addAll(info.signatures)
        return digests
    }

    private fun commitPackageInstallerSession(context: Context, apkFile: File): String? {
        val installer = context.packageManager.packageInstaller
        var sessionId = -1
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apkFile.length())
            }
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                        session.fsync(out)
                    }
                }
                val callbackIntent = Intent(context, UpdateInstallReceiver::class.java)
                val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, piFlags)
                session.commit(pending.intentSender)
            }
            null
        } catch (t: Throwable) {
            if (sessionId >= 0) {
                runCatching { installer.abandonSession(sessionId) }
            }
            Log.w(TAG, "PackageInstaller session failed", t)
            t.message ?: t.javaClass.simpleName
        }
    }
}

internal fun normalizeVersion(raw: String): String =
    raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+').trim()

internal fun isNewerVersion(remote: String, local: String): Boolean {
    val rParts = normalizeVersion(remote).split('.').map { it.toIntOrNull() ?: return false }
    val lParts = normalizeVersion(local).split('.').map { it.toIntOrNull() ?: 0 }
    if (rParts.isEmpty()) return false
    val count = maxOf(rParts.size, lParts.size)
    for (i in 0 until count) {
        val r = rParts.getOrElse(i) { 0 }
        val l = lParts.getOrElse(i) { 0 }
        if (r != l) return r > l
    }
    return false
}

internal fun parseReleaseJson(json: String): AppUpdater.ReleaseInfo? {
    val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val tag = obj.optString("tag_name").trim()
    if (tag.isEmpty()) return null
    val notes = obj.optString("body").orEmpty()
    val assets = obj.optJSONArray("assets") ?: return null
    var bestName = ""
    var bestUrl = ""
    var bestSize = 0L
    for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name").trim()
        val url = asset.optString("browser_download_url").trim()
        if (!name.endsWith(".apk", ignoreCase = true) || url.isEmpty()) continue
        val isReleaseApk = name.contains("release", ignoreCase = true) && !name.contains("debug", ignoreCase = true)
        if (bestUrl.isEmpty() || isReleaseApk) {
            bestName = name
            bestUrl = url
            bestSize = asset.optLong("size", 0L)
            if (isReleaseApk) break
        }
    }
    if (bestUrl.isEmpty()) return null
    return AppUpdater.ReleaseInfo(
        version = normalizeVersion(tag),
        tagName = tag,
        notes = notes,
        apkUrl = bestUrl,
        apkName = bestName,
        apkSizeBytes = bestSize,
    )
}
