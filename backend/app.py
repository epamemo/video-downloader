"""
Video Downloader backend.

API kecil di atas yt-dlp, dipakai oleh web (folder static/) dan app Android.

  POST /api/info              {url}            -> info video + pilihan kualitas
  POST /api/download          {url, quality}   -> {job_id}
  GET  /api/jobs/{id}                          -> status & progress
  GET  /api/jobs/{id}/file                     -> file hasil download

Env opsional:
  API_TOKEN      kalau di-set, setiap request /api wajib bawa header X-API-Token (atau ?token=)
  COOKIES_FILE   path cookies.txt (format Netscape) untuk konten yang butuh login (IG/FB)
  DOWNLOAD_DIR   folder sementara hasil download (default: ./downloads)
  JOB_TTL        detik sebelum file hasil dihapus (default: 3600)
  MAX_WORKERS    jumlah download paralel (default: 3)
"""

from __future__ import annotations

import os
import re
import shutil
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any

import yt_dlp
from fastapi import Depends, FastAPI, Header, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

BASE_DIR = Path(__file__).resolve().parent
DOWNLOAD_DIR = Path(os.getenv("DOWNLOAD_DIR", BASE_DIR / "downloads"))
DOWNLOAD_DIR.mkdir(parents=True, exist_ok=True)
API_TOKEN = os.getenv("API_TOKEN", "").strip()
COOKIES_FILE = os.getenv("COOKIES_FILE", "").strip()
JOB_TTL = int(os.getenv("JOB_TTL", "3600"))
MAX_WORKERS = int(os.getenv("MAX_WORKERS", "3"))

QUALITIES = ["best", "2160", "1440", "1080", "720", "480", "360", "audio"]

app = FastAPI(title="Video Downloader")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

executor = ThreadPoolExecutor(max_workers=MAX_WORKERS)
jobs: dict[str, dict[str, Any]] = {}
jobs_lock = threading.Lock()

URL_RE = re.compile(r"https?://\S+")


# ---------------------------------------------------------------- helpers


def require_token(
    x_api_token: str | None = Header(default=None),
    token: str | None = Query(default=None),
) -> None:
    if API_TOKEN and (x_api_token or token) != API_TOKEN:
        raise HTTPException(status_code=401, detail="Token API salah atau belum diisi.")


def extract_url(text: str) -> str:
    """Teks share dari Android sering berisi kalimat + link; ambil link-nya saja."""
    m = URL_RE.search(text or "")
    if not m:
        raise HTTPException(status_code=400, detail="Link tidak ditemukan.")
    return m.group(0).rstrip(").,]>'\"")


def base_opts() -> dict[str, Any]:
    opts: dict[str, Any] = {
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "noplaylist": True,
        "restrictfilenames": False,
        "windowsfilenames": True,
        "socket_timeout": 30,
        "retries": 3,
    }
    if COOKIES_FILE and Path(COOKIES_FILE).exists():
        opts["cookiefile"] = COOKIES_FILE
    return opts


def friendly_error(e: Exception) -> str:
    msg = str(e)
    msg = re.sub(r"\x1b\[[0-9;]*m", "", msg)  # warna ANSI
    msg = msg.replace("ERROR: ", "")
    low = msg.lower()
    if "unsupported url" in low:
        return "Situs ini belum didukung."
    if "login" in low or "cookies" in low or "private" in low:
        return "Konten ini butuh login / bersifat privat. Atur COOKIES_FILE di server."
    return msg[:400]


def format_opts(quality: str) -> dict[str, Any]:
    if quality == "audio":
        return {
            "format": "bestaudio/best",
            "postprocessors": [
                {"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "192"}
            ],
        }
    res = "res" if quality == "best" else f"res:{quality}"
    return {
        "format": "bv*+ba/b",
        # utamakan resolusi yang diminta, lalu codec yang paling kompatibel di HP
        "format_sort": [res, "vcodec:h264", "acodec:m4a"],
        "merge_output_format": "mp4",
    }


# ---------------------------------------------------------------- models


class InfoRequest(BaseModel):
    url: str


class DownloadRequest(BaseModel):
    url: str
    quality: str = "best"


# ---------------------------------------------------------------- routes


@app.get("/api/health")
def health() -> dict[str, Any]:
    return {"ok": True, "yt_dlp": yt_dlp.version.__version__, "token_required": bool(API_TOKEN)}


@app.post("/api/info", dependencies=[Depends(require_token)])
def info(req: InfoRequest) -> dict[str, Any]:
    url = extract_url(req.url)
    try:
        with yt_dlp.YoutubeDL(base_opts()) as ydl:
            data = ydl.extract_info(url, download=False)
    except yt_dlp.utils.DownloadError as e:
        raise HTTPException(status_code=422, detail=friendly_error(e))

    if data.get("_type") == "playlist" and data.get("entries"):
        data = next(iter(data["entries"]))

    formats = data.get("formats") or []
    heights = sorted(
        {f["height"] for f in formats if f.get("height") and f.get("vcodec") not in (None, "none")},
        reverse=True,
    )
    has_video = bool(heights) or data.get("vcodec") not in (None, "none")

    options = [{"id": "best", "label": "Kualitas terbaik"}]
    for q in QUALITIES[1:-1]:
        if any(h >= int(q) for h in heights) and int(q) <= (heights[0] if heights else 0):
            options.append({"id": q, "label": f"{q}p"})
    options.append({"id": "audio", "label": "Audio saja (MP3)"})
    if not has_video:
        options = [o for o in options if o["id"] in ("best", "audio")]

    return {
        "url": url,
        "title": data.get("title") or "Video",
        "thumbnail": data.get("thumbnail"),
        "uploader": data.get("uploader") or data.get("channel"),
        "duration": data.get("duration"),
        "site": data.get("extractor_key") or data.get("extractor"),
        "options": options,
    }


@app.post("/api/download", dependencies=[Depends(require_token)])
def start_download(req: DownloadRequest) -> dict[str, str]:
    url = extract_url(req.url)
    if req.quality not in QUALITIES:
        raise HTTPException(status_code=400, detail="Kualitas tidak dikenal.")
    job_id = uuid.uuid4().hex
    with jobs_lock:
        jobs[job_id] = {
            "id": job_id,
            "url": url,
            "quality": req.quality,
            "status": "queued",
            "progress": 0.0,
            "speed": None,
            "eta": None,
            "filename": None,
            "filesize": None,
            "error": None,
            "created": time.time(),
        }
    executor.submit(run_job, job_id)
    return {"job_id": job_id}


@app.get("/api/jobs/{job_id}", dependencies=[Depends(require_token)])
def job_status(job_id: str) -> dict[str, Any]:
    job = jobs.get(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job tidak ditemukan / sudah kedaluwarsa.")
    return {k: v for k, v in job.items() if k != "filepath"}


@app.get("/api/jobs/{job_id}/file", dependencies=[Depends(require_token)])
def job_file(job_id: str) -> FileResponse:
    job = jobs.get(job_id)
    if not job or job["status"] != "done" or not job.get("filepath"):
        raise HTTPException(status_code=404, detail="File belum siap.")
    path = Path(job["filepath"])
    if not path.exists():
        raise HTTPException(status_code=410, detail="File sudah dihapus dari server.")
    return FileResponse(path, filename=job["filename"], media_type="application/octet-stream")


# ---------------------------------------------------------------- worker


def update(job_id: str, **kw: Any) -> None:
    with jobs_lock:
        if job_id in jobs:
            jobs[job_id].update(kw)


def run_job(job_id: str) -> None:
    job = jobs[job_id]
    out_dir = DOWNLOAD_DIR / job_id
    out_dir.mkdir(parents=True, exist_ok=True)

    def hook(d: dict[str, Any]) -> None:
        if d["status"] == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate")
            done = d.get("downloaded_bytes") or 0
            update(
                job_id,
                status="downloading",
                progress=round(done / total * 100, 1) if total else 0.0,
                speed=d.get("speed"),
                eta=d.get("eta"),
            )
        elif d["status"] == "finished":
            update(job_id, status="processing", progress=100.0, eta=None)

    opts = base_opts() | format_opts(job["quality"]) | {
        "outtmpl": str(out_dir / "%(title).80B [%(id)s].%(ext)s"),
        "progress_hooks": [hook],
        "postprocessor_hooks": [lambda d: update(job_id, status="processing")],
    }

    try:
        update(job_id, status="downloading")
        with yt_dlp.YoutubeDL(opts) as ydl:
            ydl.extract_info(job["url"], download=True)
        files = [p for p in out_dir.iterdir() if p.is_file() and not p.name.endswith((".part", ".ytdl"))]
        if not files:
            raise RuntimeError("File hasil download tidak ditemukan.")
        final = max(files, key=lambda p: p.stat().st_size)
        update(
            job_id,
            status="done",
            progress=100.0,
            filepath=str(final),
            filename=final.name,
            filesize=final.stat().st_size,
        )
    except Exception as e:  # noqa: BLE001
        update(job_id, status="error", error=friendly_error(e))
        shutil.rmtree(out_dir, ignore_errors=True)


def cleaner() -> None:
    while True:
        time.sleep(300)
        now = time.time()
        with jobs_lock:
            expired = [j for j, v in jobs.items() if now - v["created"] > JOB_TTL]
            for j in expired:
                jobs.pop(j, None)
        for j in expired:
            shutil.rmtree(DOWNLOAD_DIR / j, ignore_errors=True)


threading.Thread(target=cleaner, daemon=True).start()

# Web UI disajikan dari server yang sama.
app.mount("/", StaticFiles(directory=BASE_DIR / "static", html=True), name="static")
