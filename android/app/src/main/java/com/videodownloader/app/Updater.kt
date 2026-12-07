package com.videodownloader.app

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Update otomatis dari GitHub Releases (repo di BuildConfig.UPDATE_REPO):
 * cek rilis terbaru -> kalau lebih baru, APK langsung diunduh di background ->
 * user tinggal tekan "Instal" (menimpa app lama, data tetap).
 */
object Updater {
    data class Release(val version: String, val apkUrl: String, val size: Long, val assetName: String)

    sealed interface State {
        data object Idle : State
        data class Downloading(val version: String, val percent: Int) : State
        data class Ready(val version: String, val file: File) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private const val PREFS = "updater"
    private const val CHANNEL = "app_update"
    const val ACTION_INSTALL = "com.videodownloader.app.INSTALL_UPDATE"
    private const val WORK_NAME = "app-update"

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.filesDir, "updates").apply { mkdirs() }

    /** Pulihkan status "siap diinstal" setelah app dibuka ulang; hapus APK lama yang sudah terpasang. */
    fun restore(context: Context) {
        val v = prefs(context).getString("ready_version", null)
        val f = prefs(context).getString("ready_file", null)?.let(::File)
        if (v != null && f != null && f.exists() && isNewer(v, currentVersion)) {
            _state.value = State.Ready(v, f)
        } else {
            prefs(context).edit().remove("ready_version").remove("ready_file").apply()
            dir(context).listFiles()?.forEach { it.delete() }
            if (_state.value is State.Ready) _state.value = State.Idle
        }
    }

    /**
     * Cek rilis terbaru dan, kalau ada yang lebih baru, langsung mulai download di background.
     * [minIntervalMs] membatasi seberapa sering GitHub dicek (API tanpa login: 60 request/jam).
     */
    suspend fun checkAndDownload(context: Context, minIntervalMs: Long) {
        restore(context)
        if (_state.value !is State.Idle) return
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong("last_check", 0) < minIntervalMs) return
        val rel = runCatching { latestRelease() }.getOrNull() ?: return
        p.edit().putLong("last_check", System.currentTimeMillis()).apply()
        if (isNewer(rel.version, currentVersion)) startDownload(context, rel)
    }

    private suspend fun latestRelease(): Release? = withContext(Dispatchers.IO) {
        val conn = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (conn.responseCode != 200) return@withContext null
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = o.getString("tag_name").removePrefix("v")
            val assets = o.getJSONArray("assets")
            val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.getString("name").endsWith(".apk") }
            // Pilih APK yang cocok dengan CPU HP, kalau tidak ada pakai yang universal.
            val wanted = Build.SUPPORTED_ABIS.mapNotNull { ABI_SUFFIX[it] } + "universal"
            val asset = wanted.firstNotNullOfOrNull { suffix ->
                apks.firstOrNull { it.getString("name").endsWith("-$suffix.apk") }
            } ?: return@withContext null
            Release(version, asset.getString("browser_download_url"), asset.optLong("size"), asset.getString("name"))
        } finally {
            conn.disconnect()
        }
    }

    private val ABI_SUFFIX = mapOf("arm64-v8a" to "arm64", "armeabi-v7a" to "arm32", "x86_64" to "x86_64")

    fun startDownload(context: Context, rel: Release) {
        _state.value = State.Downloading(rel.version, 0)
        val req = OneTimeWorkRequestBuilder<UpdateWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("url" to rel.apkUrl, "version" to rel.version, "size" to rel.size))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, req)
    }

    /** Buka installer Android. Pertama kali, minta izin "instal aplikasi tidak dikenal". */
    fun install(activity: Activity) {
        val ready = _state.value as? State.Ready ?: run { restore(activity); _state.value as? State.Ready } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "Izinkan \"Instal aplikasi\" untuk Video Downloader, lalu kembali dan tekan Instal lagi.", Toast.LENGTH_LONG).show()
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", ready.file)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    internal fun onProgress(version: String, percent: Int) {
        _state.value = State.Downloading(version, percent)
    }

    internal fun onDownloaded(context: Context, version: String, file: File) {
        prefs(context).edit().putString("ready_version", version).putString("ready_file", file.absolutePath).apply()
        _state.value = State.Ready(version, file)
        val open = Intent(context, MainActivity::class.java).setAction(ACTION_INSTALL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Update v$version siap diinstal")
            .setContentText("Ketuk untuk menginstal")
            .setContentIntent(PendingIntent.getActivity(context, 7, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(NOTIF_READY, n) }
    }

    internal fun onFailed() {
        _state.value = State.Idle
    }

    fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel(CHANNEL, "Update aplikasi", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    internal const val NOTIF_PROGRESS = 7001
    internal const val NOTIF_READY = 7002
    internal const val CHANNEL_ID = CHANNEL

    /** Bandingkan versi "1.2.3" secara numerik. */
    fun isNewer(a: String, b: String): Boolean {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

/** Mengunduh APK update di background dengan notifikasi progres. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString("url") ?: return@withContext Result.failure()
        val version = inputData.getString("version") ?: return@withContext Result.failure()
        val expected = inputData.getLong("size", 0)
        val dir = File(applicationContext.filesDir, "updates").apply { mkdirs() }
        val tmp = File(dir, "download.tmp")
        val target = File(dir, "VideoDownloader-$version.apk")
        Updater.ensureChannel(applicationContext)
        runCatching { setForeground(info(version, 0)) }

        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expected
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        if (isStopped) return@withContext Result.failure()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != last) {
                            last = pct
                            Updater.onProgress(version, pct)
                            runCatching { setForeground(info(version, pct)) }
                        }
                    }
                }
            }
            conn.disconnect()
            if (expected > 0 && tmp.length() != expected) throw IllegalStateException("Ukuran file tidak cocok")
            dir.listFiles()?.filter { it != tmp }?.forEach { it.delete() }
            tmp.renameTo(target)
            Updater.onDownloaded(applicationContext, version, target)
            Result.success()
        } catch (e: Exception) {
            tmp.delete()
            Updater.onFailed()
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private fun info(version: String, pct: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, Updater.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Mengunduh update v$version")
            .setContentText("$pct%")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(Updater.NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(Updater.NOTIF_PROGRESS, n)
        }
    }
}
