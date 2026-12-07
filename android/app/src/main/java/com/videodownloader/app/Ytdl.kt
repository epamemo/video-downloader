package com.videodownloader.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class QualityOption(val id: String, val label: String)

data class MediaInfo(
    val url: String,
    val title: String,
    val thumbnail: String?,
    val uploader: String?,
    val duration: Int?,
    val site: String?,
    val options: List<QualityOption>,
)

/**
 * Mesin download yang berjalan di HP sendiri: yt-dlp (Python) + ffmpeg
 * dari library youtubedl-android. Tidak butuh server.
 */
object Ytdl {
    sealed interface State {
        data object Preparing : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Preparing)
    val state: StateFlow<State> = _state

    private val initLock = Mutex()
    private const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000

    private val HEIGHTS = listOf(2160, 1440, 1080, 720, 480, 360)

    /** Ekstrak Python/yt-dlp/ffmpeg (sekali, beberapa detik saat pertama dibuka). */
    suspend fun ensureReady(context: Context) = initLock.withLock {
        if (_state.value == State.Ready) return@withLock
        withContext(Dispatchers.IO) {
            try {
                _state.value = State.Preparing
                YoutubeDL.init(context.applicationContext)
                FFmpeg.init(context.applicationContext)
                _state.value = State.Ready
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: "Gagal menyiapkan mesin download.")
                throw e
            }
        }
    }

    /**
     * yt-dlp versi bawaan library cepat usang (situs sering berubah),
     * jadi diperbarui otomatis maksimal sekali sehari.
     */
    suspend fun autoUpdate(context: Context) {
        val sp = context.getSharedPreferences("ytdl", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong("last_update", 0) < UPDATE_INTERVAL_MS) return
        runCatching { update(context) }.onSuccess {
            sp.edit().putLong("last_update", System.currentTimeMillis()).apply()
        }
    }

    /** @return pesan hasil update untuk ditampilkan. */
    suspend fun update(context: Context): String = withContext(Dispatchers.IO) {
        ensureReady(context)
        when (YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)) {
            YoutubeDL.UpdateStatus.DONE -> "yt-dlp diperbarui ke ${version(context)}"
            else -> "yt-dlp sudah versi terbaru (${version(context)})"
        }
    }

    fun version(context: Context): String = YoutubeDL.versionName(context) ?: YoutubeDL.version(context) ?: "bawaan"

    suspend fun info(context: Context, url: String): MediaInfo = withContext(Dispatchers.IO) {
        ensureReady(context)
        val req = YoutubeDLRequest(url).addOption("--no-playlist")
        val v = try {
            YoutubeDL.getInfo(req)
        } catch (e: Exception) {
            throw Exception(friendlyError(e))
        }
        val noFfmpeg = !ffmpegUsable(context)
        val heights = v.formats.orEmpty()
            .filter { it.height > 0 && it.vcodec != null && it.vcodec != "none" }
            // tanpa ffmpeg video & audio tidak bisa digabung: hanya format yang sudah berisi audio
            .filter { !noFfmpeg || (it.acodec != null && it.acodec != "none") }
            .map { it.height }
            .ifEmpty { listOfNotNull(v.height.takeIf { it > 0 }) }
        val maxH = heights.maxOrNull() ?: 0

        val options = buildList {
            add(QualityOption("best", "Kualitas terbaik"))
            HEIGHTS.filter { it <= maxH }.forEach { add(QualityOption(it.toString(), "${it}p")) }
            add(QualityOption("audio", if (noFfmpeg) "Audio saja (M4A)" else "Audio saja (MP3)"))
        }
        MediaInfo(
            url = url,
            title = v.title ?: v.fulltitle ?: "Video",
            thumbnail = v.thumbnail,
            uploader = v.uploader,
            duration = v.duration.takeIf { it > 0 },
            site = v.extractorKey ?: v.extractor,
            options = options,
        )
    }

    /**
     * Unduh ke folder sementara di cache app. Pemanggil yang memindahkan
     * hasilnya ke folder Download (lihat [saveToDownloads]).
     */
    suspend fun download(
        context: Context,
        url: String,
        quality: String,
        processId: String,
        onProgress: (percent: Float, etaSec: Long, line: String) -> Unit,
    ): File {
        ensureReady(context)
        val dir = File(context.cacheDir, "dl/$processId").apply { deleteRecursively(); mkdirs() }
        val req = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("--no-mtime")
            .addOption("--windows-filenames")
            .addOption("-o", "${dir.absolutePath}/%(title).80B [%(id)s].%(ext)s")
        val noFfmpeg = !ffmpegUsable(context)
        if (noFfmpeg) {
            // Mode tanpa ffmpeg: satu file yang sudah lengkap, tanpa konversi.
            if (quality == "audio") {
                req.addOption("-f", "bestaudio[ext=m4a]/bestaudio/b")
            } else {
                val res = if (quality == "best") "res" else "res:$quality"
                req.addOption("-f", "b").addOption("-S", "$res,ext:mp4:m4a")
            }
        } else if (quality == "audio") {
            req.addOption("-f", "bestaudio/best")
                .addOption("-x")
                .addOption("--audio-format", "mp3")
                .addOption("--audio-quality", "192K")
        } else {
            val res = if (quality == "best") "res" else "res:$quality"
            // utamakan resolusi yang dipilih, lalu codec yang paling kompatibel di HP
            req.addOption("-f", "bv*+ba/b")
                .addOption("-S", "$res,vcodec:h264,acodec:m4a")
                .addOption("--merge-output-format", "mp4")
        }

        try {
            runInterruptible(Dispatchers.IO) {
                YoutubeDL.execute(req, processId) { p, eta, line -> onProgress(p, eta, line) }
            }
        } catch (e: Exception) {
            YoutubeDL.destroyProcessById(processId)
            dir.deleteRecursively()
            if (e is InterruptedException || e is YoutubeDL.CanceledException) throw kotlinx.coroutines.CancellationException("Dibatalkan")
            // ffmpeg ternyata tidak bisa jalan di HP ini -> ingat, lalu ulangi tanpa ffmpeg
            if (!noFfmpeg && (e.message ?: "").contains("ffmpeg", ignoreCase = true)) {
                markFfmpegBroken(context)
                return download(context, url, quality, processId, onProgress)
            }
            throw Exception(friendlyError(e))
        }

        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw Exception("File hasil download tidak ditemukan.")
    }

    /**
     * ffmpeg bawaan library (0.18.1) dikompilasi untuk page size 4 KB, jadi gagal
     * di HP dengan page size 16 KB (sebagian HP Android 15+ terbaru). Di HP seperti itu
     * app memakai mode tanpa ffmpeg.
     */
    fun ffmpegUsable(context: Context): Boolean =
        Os.sysconf(OsConstants._SC_PAGESIZE) <= 4096 &&
            !context.getSharedPreferences("ytdl", Context.MODE_PRIVATE).getBoolean("ffmpeg_broken", false)

    private fun markFfmpegBroken(context: Context) {
        context.getSharedPreferences("ytdl", Context.MODE_PRIVATE).edit().putBoolean("ffmpeg_broken", true).apply()
    }

    fun cancel(processId: String) {
        YoutubeDL.destroyProcessById(processId)
    }

    /** Pindahkan file ke Download/VideoDownloader agar terlihat di galeri / file manager. */
    suspend fun saveToDownloads(context: Context, file: File): Uri? = withContext(Dispatchers.IO) {
        val mime = mimeOf(file.name)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("Tidak bisa membuat file di folder Download.")
                resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
                dir.mkdirs()
                val target = uniqueFile(dir, file.name)
                file.copyTo(target)
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
                null
            }
        } finally {
            file.parentFile?.deleteRecursively()
        }
    }

    suspend fun loadBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            (URL(url).openConnection() as HttpURLConnection).run {
                connectTimeout = 10_000
                readTimeout = 15_000
                inputStream.use { BitmapFactory.decodeStream(it) }
            }
        }.getOrNull()
    }

    const val FOLDER = "VideoDownloader"

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 1
        while (f.exists()) {
            f = File(dir, "${name.substringBeforeLast('.')} ($i).${name.substringAfterLast('.')}")
            i++
        }
        return f
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    private fun friendlyError(e: Exception): String {
        val raw = (e.message ?: e.toString())
        val msg = raw.lines().lastOrNull { it.contains("ERROR:") }?.substringAfter("ERROR:")?.trim()
            ?: raw.lines().firstOrNull { it.isNotBlank() }?.trim()
            ?: "Gagal."
        val low = msg.lowercase()
        return when {
            "unsupported url" in low -> "Situs ini belum didukung."
            "login" in low || "cookies" in low || "private" in low ->
                "Konten ini butuh login atau bersifat privat."
            "unable to download" in low && "network" in low -> "Koneksi internet bermasalah."
            else -> msg.take(300)
        }
    }
}

/** Ambil link pertama dari teks share ("Lihat video ini https://youtu.be/xxx"). */
fun extractUrl(text: String?): String? =
    text?.let { Regex("""https?://\S+""").find(it)?.value?.trimEnd(')', '.', ',', ']', '>', '"', '\'') }

fun formatDuration(sec: Int?): String {
    if (sec == null || sec <= 0) return ""
    val h = sec / 3600
    val m = sec % 3600 / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
