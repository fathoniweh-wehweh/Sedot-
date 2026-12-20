# Sedot

Browser sederhana (multi-tab) dengan pendeteksi video otomatis dan pengunduh multi-segmen (4/8/12/16 koneksi).

- Mendeteksi `.mp4 .webm .mkv .mov .m4v` dan HLS `.m3u8` (VOD, tidak terenkripsi).
- HLS digabung lalu diubah ke MP4 tanpa re-encode, siap diedit di CapCut/VN/InShot.
- Hasil tersimpan di `Movies/Sedot`.
- YouTube sengaja tidak didukung. Minta file sumber ke kreator kampanye.
- Peringatan legalitas muncul sebelum unduhan pertama.

Batasan: stream terenkripsi/DRM dan siaran langsung tidak didukung. Unduhan tidak bisa dilanjutkan setelah aplikasi ditutup paksa.

## Build APK (tanpa komputer)
1. Push proyek ini ke GitHub (branch `main`).
2. Buka tab **Actions** → workflow **Build APK** (jalan otomatis saat push).
3. Setelah hijau, buka run-nya → bagian **Artifacts** → unduh `Sedot-debug-apk` → ekstrak → pasang `app-debug.apk`.
