#!/usr/bin/env bash
# Rilis versi baru app Android ke GitHub Releases.
# App yang sudah terpasang akan menemukan rilis ini, mengunduhnya di background,
# lalu user tinggal tekan "Instal".
#
#   scripts/release.sh 1.1.0 "Catatan rilis singkat"
#
# Butuh: gh (login), Android Studio (JDK), dan kunci rilis di
# ~/.config/videodownloader/keystore.properties (semua rilis wajib pakai kunci yang sama).
set -euo pipefail

VERSION="${1:?Pakai: scripts/release.sh <versi, mis. 1.1.0> [catatan]}"
NOTES="${2:-Rilis v$VERSION}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="epamemo/video-downloader"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"

[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Versi harus x.y.z"; exit 1; }
[ -f "${VD_KEYSTORE_PROPERTIES:-$HOME/.config/videodownloader/keystore.properties}" ] \
  || { echo "Kunci rilis tidak ditemukan."; exit 1; }
if gh release view "v$VERSION" --repo "$REPO" >/dev/null 2>&1; then
  echo "Rilis v$VERSION sudah ada."; exit 1
fi

cd "$ROOT"
printf "# Diubah oleh scripts/release.sh\nversionName=%s\n" "$VERSION" > android/version.properties

(cd android && ./gradlew --no-daemon -q assembleRelease)

OUT="$ROOT/dist"
rm -rf "$OUT" && mkdir -p "$OUT"
APK="android/app/build/outputs/apk/release"
cp "$APK/app-arm64-v8a-release.apk"   "$OUT/VideoDownloader-arm64.apk"
cp "$APK/app-armeabi-v7a-release.apk" "$OUT/VideoDownloader-arm32.apk"
cp "$APK/app-x86_64-release.apk"      "$OUT/VideoDownloader-x86_64.apk"
cp "$APK/app-universal-release.apk"   "$OUT/VideoDownloader-universal.apk"

git add android/version.properties
git commit -m "Rilis v$VERSION" || true
git tag -a "v$VERSION" -m "v$VERSION"
git push origin HEAD "v$VERSION"

gh release create "v$VERSION" --repo "$REPO" --title "v$VERSION" --notes "$NOTES

**Install:** pilih \`VideoDownloader-arm64.apk\` (hampir semua HP). HP lama 32-bit: \`arm32\`. Tidak yakin: \`universal\`.
Kalau app sudah terpasang, update otomatis terunduh di background. Tinggal tekan **Instal**." \
  "$OUT"/*.apk

echo "Selesai: https://github.com/$REPO/releases/tag/v$VERSION"
