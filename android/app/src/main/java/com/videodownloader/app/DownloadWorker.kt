package com.videodownloader.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException

/**
 * Download di background (tetap jalan walau layar share ditutup):
 * yt-dlp mengunduh langsung di HP -> file dipindah ke Download/VideoDownloader.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val nm = context.getSystemService(NotificationManager::class.java)
    private val notifId = id.hashCode()
    private val processId = id.toString()

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val quality = inputData.getString(KEY_QUALITY) ?: "best"
        val title = inputData.getString(KEY_TITLE) ?: "Video"
        ensureChannel(applicationContext)

        runCatching { setForeground(foregroundInfo(title, "Menyiapkan…", 0, true)) }

        return try {
            var lastPct = -1
            var processing = false
            val file = Ytdl.download(applicationContext, url, quality, processId) { p, eta, line ->
                val pct = p.toInt().coerceIn(0, 100)
                if (!processing && (line.contains("[Merger]") || line.contains("[ExtractAudio]") || line.contains("[VideoConvertor]"))) {
                    processing = true
                    show(title, "Memproses…", 100, true)
                } else if (!processing && pct != lastPct && p >= 0) {
                    lastPct = pct
                    val etaText = if (eta > 0) " · sisa ${formatDuration(eta.toInt())}" else ""
                    show(title, "Mengunduh… $pct%$etaText", pct, false)
                }
            }
            show(title, "Menyimpan…", 100, true)
            val uri = Ytdl.saveToDownloads(applicationContext, file)
            notifyResult(title, "Tersimpan di Download/${Ytdl.FOLDER}", uri, file.name, failed = false)
            Result.success()
        } catch (e: CancellationException) {
            Ytdl.cancel(processId)
            throw e
        } catch (e: Exception) {
            notifyResult(title, e.message ?: "Gagal mengunduh.", null, null, failed = true)
            Result.failure()
        }
    }

    /** Notifikasi progres; dipanggil dari thread pembaca output yt-dlp. */
    private fun show(title: String, text: String, progress: Int, indeterminate: Boolean) {
        runCatching { nm.notify(notifId, buildProgress(title, text, progress, indeterminate)) }
    }

    private fun buildProgress(title: String, text: String, progress: Int, indeterminate: Boolean) =
        NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)
            .addAction(0, "Batal", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()

    private fun foregroundInfo(title: String, text: String, progress: Int, indeterminate: Boolean): ForegroundInfo {
        val n = buildProgress(title, text, progress, indeterminate)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, n)
        }
    }

    private fun notifyResult(title: String, text: String, uri: Uri?, filename: String?, failed: Boolean) {
        val b = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (failed) "Gagal: $title" else (filename ?: title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        if (uri != null && filename != null) {
            val open = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, Ytdl.mimeOf(filename))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            b.setContentIntent(
                PendingIntent.getActivity(applicationContext, notifId, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
        // id lain dari notifikasi foreground supaya tidak ikut hilang saat worker selesai
        runCatching { nm.notify(notifId + 1, b.build()) }
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val CHANNEL_DONE = "downloads_done"
        private const val KEY_URL = "url"
        private const val KEY_QUALITY = "quality"
        private const val KEY_TITLE = "title"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Progres download", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Download selesai", NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun enqueue(context: Context, url: String, quality: String, title: String) {
            val req = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(KEY_URL to url, KEY_QUALITY to quality, KEY_TITLE to title))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("dl-$url-$quality", ExistingWorkPolicy.KEEP, req)
        }
    }
}
