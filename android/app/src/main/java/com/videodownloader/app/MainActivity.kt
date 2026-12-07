package com.videodownloader.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {

    private var sharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sharedUrl = intent.getStringExtra(EXTRA_URL)
        if (intent.action == Updater.ACTION_INSTALL) Updater.install(this)

        setContent {
            AppTheme {
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) { Updater.checkAndDownload(this@MainActivity, minIntervalMs = 30 * 60 * 1000L) }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier
                            .safeDrawingPadding()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("Video Downloader", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "Tempel link, atau Share video ke app ini.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        UpdateBanner(onInstall = { Updater.install(this@MainActivity) })

                        Card(Modifier.padding(top = 4.dp)) {
                            Column(Modifier.padding(16.dp)) {
                                // key: panel dibuat ulang saat ada link baru dari share
                                androidx.compose.runtime.key(sharedUrl) {
                                    DownloadPanel(initialUrl = sharedUrl, showInput = true, onQueued = {
                                        Toast.makeText(this@MainActivity, "Download dimulai — cek notifikasi", Toast.LENGTH_SHORT).show()
                                    })
                                }
                            }
                        }

                        Text(
                            "Tersimpan di folder Download/VideoDownloader",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Versi ${Updater.currentVersion}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = {
                                scope.launch {
                                    Updater.checkAndDownload(this@MainActivity, minIntervalMs = 0)
                                    if (Updater.state.value == Updater.State.Idle) {
                                        Toast.makeText(this@MainActivity, "Sudah versi terbaru", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text("Cek update") }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // kembali dari layar izin "instal aplikasi" atau installer
        Updater.restore(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Updater.ACTION_INSTALL) Updater.install(this)
        intent.getStringExtra(EXTRA_URL)?.let { sharedUrl = it }
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
