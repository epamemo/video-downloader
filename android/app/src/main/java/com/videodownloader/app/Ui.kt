package com.videodownloader.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFF60A5FA))
        else -> lightColorScheme(primary = Color(0xFF2563EB))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Izin yang dibutuhkan sebelum mulai download (notifikasi di Android 13+, storage di Android 8–9). */
private fun neededPermissions(ctx: Context): Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()

/**
 * Panel utama: input link -> info video -> pilihan kualitas.
 * Dipakai di layar utama dan di bottom sheet "Share".
 */
@Composable
fun DownloadPanel(
    initialUrl: String?,
    showInput: Boolean,
    onQueued: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine by Ytdl.state.collectAsState()

    var url by remember { mutableStateOf(initialUrl.orEmpty()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    var pending by remember { mutableStateOf<QualityOption?>(null) }

    fun search() {
        val link = extractUrl(url) ?: run { error = "Link tidak valid."; return }
        url = link
        error = null; info = null; thumb = null; loading = true
        scope.launch {
            try {
                val i = Ytdl.info(ctx, link)
                info = i
                i.thumbnail?.let { thumb = Ytdl.loadBitmap(it) }
            } catch (e: Exception) {
                error = e.message
            } finally {
                loading = false
            }
        }
    }

    fun queue(opt: QualityOption) {
        val i = info ?: return
        DownloadWorker.enqueue(ctx, i.url, opt.id, i.title)
        onQueued()
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pending?.let { queue(it) }  // tetap lanjut walau izin notifikasi ditolak
        pending = null
    }

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) search()
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showInput) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Tempel link YouTube, Facebook, Instagram…") },
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                    if (!clip.isNullOrBlank()) { url = clip.trim(); search() }
                }, modifier = Modifier.weight(1f)) { Text("Tempel") }
                Button(onClick = { search() }, enabled = !loading && url.isNotBlank(), modifier = Modifier.weight(1f)) {
                    Text("Cari")
                }
            }
        }

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(if (engine == Ytdl.State.Preparing) "Menyiapkan (hanya pertama kali)…" else "Mengambil info video…")
            }
        }

        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            if (!showInput) OutlinedButton(onClick = { search() }) { Text("Coba lagi") }
        }

        info?.let { i ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier
                        .width(128.dp)
                        .height(72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    thumb?.let {
                        Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(i.title, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(i.site, i.uploader, formatDuration(i.duration).ifBlank { null }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text("Pilih kualitas:", style = MaterialTheme.typography.labelLarge)
            i.options.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { opt ->
                        val onClick = {
                            val perms = neededPermissions(ctx)
                            if (perms.isEmpty()) queue(opt) else { pending = opt; permLauncher.launch(perms) }
                        }
                        if (opt.id == "best") {
                            Button(onClick = onClick, modifier = Modifier.weight(1f)) { Text(opt.label) }
                        } else {
                            OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) { Text(opt.label) }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}


/** Banner update app: progres download di background, lalu tombol Instal. */
@Composable
fun UpdateBanner(onInstall: () -> Unit) {
    val state by Updater.state.collectAsState()
    when (val st = state) {
        Updater.State.Idle -> Unit
        is Updater.State.Downloading -> Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Mengunduh update v${st.version}… ${st.percent}%", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
        is Updater.State.Ready -> Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Update v${st.version} siap", fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("Instal untuk memperbarui. Data tetap aman.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Button(onClick = onInstall) { Text("Instal") }
            }
        }
    }
}
