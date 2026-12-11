# Laporan Task 1 — Runtime Resource dan Manifest v2

## Status

Implementasi source, lock, dan tes Task 1 sudah disiapkan. **Gerbang penerimaan build runtime belum terpenuhi**: belum ada rootfs terkonfigurasi yang berhasil dibangun dan diuji untuk kedua ABI. Artefak runtime tidak dibuat atau diklaim siap.

## Perubahan

- Menambahkan lock paket Ubuntu snapshot untuk ARM64 dan x86_64; masing-masing memuat 134 paket dengan versi, arsitektur, URL, SHA-256, dan ukuran.
- Menambahkan builder yang memverifikasi seluruh arsip sebelum konfigurasi offline, memeriksa status/audit dpkg, menjalankan smoke checks, menormalisasi rootfs, dan menghasilkan arsip deterministik.
- Memperbarui persiapan runtime agar menghasilkan manifest v2 dengan identitas bundle, checksum/ukuran/ukuran ekspansi resource, URL berbasis bundle, dan checksum library native.
- Memperluas validator dan tes untuk ABI ELF, dependency dan interpreter, status konfigurasi paket, symlink, kelengkapan Python/CA bundle, serta perilaku builder dan manifest.

## Verifikasi

- `python3 -m unittest tools.test_prepare_runtime tools.test_validate_runtime` — 33 tes lulus.
- `python3 -m unittest tools.test_release_signing` — 4 tes lulus.
- `python3 -m py_compile tools/build_runtime_rootfs.py tools/prepare_runtime.py tools/validate_runtime.py tools/test_prepare_runtime.py tools/test_validate_runtime.py` dan `git diff --check` — lulus.
- Kedua lock lolos validasi; masing-masing memiliki 134 pin paket.
- Seluruh 134 arsip paket ARM64 yang tersedia cocok dengan ukuran, SHA-256, serta metadata Package/Version/Architecture pada lock.

## Batasan dan risiko

- Percobaan persiapan ARM64 berhenti karena unduhan PRoot yang dipin pada lock lama menghasilkan HTTP 404.
- Percobaan terpisah untuk konfigurasi rootfs ARM64 menggunakan input paket terverifikasi berhenti saat dpkg gagal membuat backup link (`Permission denied`) di lingkungan Android/PRoot. Karena itu tidak ada bukti rootfs terkonfigurasi, smoke test lengkap, atau reproduksibilitas build.
- Build x86_64 tidak dijalankan karena QEMU dan Docker tidak tersedia di lingkungan ini.
- `python3 -m unittest discover -s tools` menjalankan 50 tes tetapi 14 tes APK gagal membuat fixture karena `build-tools/35.0.0/aapt2` tidak tersedia. Suite fokus Task 1 dan suite signing di atas lulus.

Build runtime kedua ABI perlu dijalankan pada Linux/CI yang mendukung konfigurasi paket target sebelum resource dipublikasikan atau Task 1 dianggap memenuhi seluruh acceptance criteria.
