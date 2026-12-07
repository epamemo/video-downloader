package com.videodownloader.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        DownloadWorker.ensureChannel(this)
        Updater.ensureChannel(this)
        // Siapkan mesin download sedini mungkin, lalu cek update yt-dlp di belakang layar.
        scope.launch {
            runCatching { Ytdl.ensureReady(this@App) }
            Ytdl.autoUpdate(this@App)
        }
        // Cek versi app baru di GitHub (maks. tiap 6 jam); kalau ada, langsung diunduh di background.
        scope.launch { Updater.checkAndDownload(this@App, minIntervalMs = 6 * 60 * 60 * 1000L) }
    }
}
