# ObscureCAM

Aplikasi kamera Android native berbahasa Kotlin dengan Camera2 API, antarmuka gelap bergaya **liquid glass**, dan logo aperture yang disediakan untuk project ini.

## Yang sudah disiapkan

- Viewfinder Camera2 dengan pergantian kamera depan/belakang, tap-to-focus, zoom digital, kompensasi exposure, dan grid komposisi.
- Mode foto, video, Bokeh/Portrait (menggunakan scene mode portrait jika didukung kamera), dan Slow-motion (memilih frame rate tertinggi yang tersedia sampai 120 fps).
- Efek kamera live: Original, Mono, Warm/Sepia, dan Aqua. Efek yang benar-benar tersedia dapat berbeda menurut Camera2 driver perangkat.
- Flash Off/Auto/On, timer foto 3/10 detik, simpan ke galeri melalui MediaStore, serta kontrol kamera bergaya glass.
- Animasi transisi dan kontrol, preview dengan panel transparan dan highlight halus.
- GitHub Actions membangun APK debug dan release pada push ke `main`/`arena/**`, pull request, tag `v*`, atau pemicu manual. Artefak disimpan 30 hari.

## Build lokal

Memerlukan JDK 17, Android SDK Platform 35, dan Gradle 8.9:

```sh
gradle --no-daemon :app:assembleDebug :app:assembleRelease
```

APK dibuat di:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

Build release CI belum ditandatangani. Untuk distribusi publik, tandatangani APK dengan keystore milik Anda dan jangan pernah menyimpan keystore/password di Git.

## Catatan kompatibilitas

- Minimum Android 8.0 (API 26). Runtime meminta izin kamera dan mikrofon untuk video; akses mikrofon tidak dibutuhkan untuk foto.
- Bokeh dan efek gambar memakai kemampuan Camera2 yang tersedia di perangkat, sehingga hasilnya bervariasi antar produsen.
- Slow-motion mencoba memilih rentang FPS tertinggi yang didukung perangkat; kamera tertentu hanya menyediakan 30 fps atau mungkin menolak konfigurasi high-FPS.
- Foto dan video disimpan lokal di `Pictures/ObscureCAM` dan `Movies/ObscureCAM`. Tidak ada upload/cloud.
