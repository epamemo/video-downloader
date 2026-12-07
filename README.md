# Video Downloader

Download video dari YouTube, Facebook, Instagram, TikTok, X/Twitter, Reddit, Vimeo, dan 1000+ situs lain (didukung [yt-dlp](https://github.com/yt-dlp/yt-dlp)).

- **Android**: cukup tempel link di app, atau dari aplikasi mana pun tekan **Share → "Download video"**, lalu pilih resolusi. **Video diunduh langsung di HP, tanpa server.** File tersimpan di `Download/VideoDownloader`.
- **Web**: buka server di browser, tempel link, pilih kualitas, lalu download. Versi web tetap butuh server, karena browser tidak bisa menjalankan yt-dlp.

```
video-downloader/
├── android/          App Android (Kotlin + Compose), yt-dlp + ffmpeg jalan di HP
├── backend/          Server untuk versi web (FastAPI + yt-dlp) + web UI di static/
└── dist/             APK siap install
```

## App Android

Install salah satu APK dari `dist/`:

| File | Untuk |
|---|---|
| `VideoDownloader-arm64.apk` (±60 MB) | Hampir semua HP Android modern. **Pilih ini.** |
| `VideoDownloader-arm32.apk` | HP lama (32-bit) |
| `VideoDownloader-universal.apk` (±200 MB) | Kalau tidak yakin, jalan di semua HP |

Ukurannya besar karena app membawa Python, yt-dlp, dan ffmpeg agar bisa mengunduh sendiri. Saat pertama dibuka, app menyiapkan semuanya beberapa detik. yt-dlp otomatis diperbarui maksimal sekali sehari di belakang layar, karena situs sering berubah.

Proses download berjalan di background dengan notifikasi progres dan tombol **Batal**. Ketuk notifikasi "Tersimpan" untuk membuka file.

**Catatan HP dengan memori page 16 KB** (sebagian HP Android 15+ terbaru): ffmpeg dari library `youtubedl-android` 0.18.1 belum mendukungnya. Di HP seperti itu app otomatis memakai mode tanpa ffmpeg: video diambil dari file yang sudah berisi audio (untuk YouTube maks. 360p) dan audio disimpan sebagai M4A, bukan MP3. Di HP biasa (4 KB), semua resolusi dan MP3 tersedia.

### Update otomatis

App mengecek [GitHub Releases](https://github.com/epamemo/video-downloader/releases) saat dibuka (dan maksimal tiap 6 jam di background). Kalau ada versi baru, APK yang cocok dengan CPU HP **langsung diunduh di background**. Setelah selesai muncul notifikasi dan tombol **Instal** di app. Tekan, lalu Android menimpa app lama dan data tetap ada. Pertama kali, Android meminta izin "Instal aplikasi tidak dikenal" untuk app ini. Di bagian bawah layar ada tombol **Cek update** untuk mengecek manual.

### Membuat rilis baru

```bash
scripts/release.sh 1.1.0 "Catatan rilis"
```

Script ini menaikkan versi, build APK yang sudah ditandatangani, membuat tag, push, lalu mengunggah APK ke GitHub Releases. Semua rilis **harus** ditandatangani dengan kunci yang sama (`~/.config/videodownloader/`). **Backup folder itu.** Kalau kuncinya hilang, update tidak bisa menimpa app lama dan user harus uninstall dulu.

Build sendiri:

```bash
cd android
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleRelease
# hasil: app/build/outputs/apk/release/
```

## Versi web


Butuh Python 3.10+ dan **ffmpeg**.

```bash
cd backend
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/uvicorn app:app --host 0.0.0.0 --port 8000
```

Buka http://localhost:8000 untuk memakai versi web.

Dengan Docker:

```bash
docker build -t video-downloader backend && docker run -p 8000:8000 video-downloader
```

### Pengaturan (env, opsional)

| Variabel | Fungsi |
|---|---|
| `API_TOKEN` | Wajibkan token di setiap request. **Pakai ini kalau server bisa diakses publik.** Isi token yang sama di pengaturan app/web. |
| `COOKIES_FILE` | Path `cookies.txt` (format Netscape) untuk konten yang butuh login, seperti sebagian besar Instagram/Facebook dan video privat. |
| `DOWNLOAD_DIR` | Folder sementara untuk hasil download (default `backend/downloads`). |
| `JOB_TTL` | Detik sebelum file dihapus dari server (default 3600). |
| `MAX_WORKERS` | Jumlah download paralel (default 3). |

### API

| Method | Path | Body / hasil |
|---|---|---|
| GET | `/api/health` | status server dan versi yt-dlp |
| POST | `/api/info` | `{url}` → judul, thumbnail, durasi, `options` kualitas |
| POST | `/api/download` | `{url, quality}` → `{job_id}` (`quality`: `best`, `1080`, `720`, …, `audio`) |
| GET | `/api/jobs/{id}` | status `queued / downloading / processing / done / error` dan progres |
| GET | `/api/jobs/{id}/file` | file hasil |

### Bonus: share dari web (PWA)

Di Chrome Android, buka web-nya lalu pilih **Add to Home screen**. Web akan muncul di menu Share juga, tanpa perlu install APK. Syaratnya web diakses lewat HTTPS.

## Catatan

- Kalau download dari situs tertentu mulai gagal, update yt-dlp: `.venv/bin/pip install -U yt-dlp`. Situs sering berubah dan yt-dlp rutin diperbarui.
- Gunakan untuk konten milik sendiri atau yang memang boleh diunduh. Hormati hak cipta dan ketentuan layanan masing-masing platform.
