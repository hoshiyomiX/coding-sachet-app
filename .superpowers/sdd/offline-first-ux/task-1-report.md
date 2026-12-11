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
- Pada percobaan awal, 14 tes APK tidak dapat membuat fixture karena AAPT2 belum ditemukan. Setelah memakai SDK dan AAPT2 yang tersedia di worktree audit-fixes, suite penuh `ANDROID_HOME=<sdk> AAPT2=<aapt2> python3 -m unittest discover -s tools -p 'test_*.py' -v` lulus: 50 tes, 0 gagal.

Build runtime kedua ABI perlu dijalankan pada Linux/CI yang mendukung konfigurasi paket target sebelum resource dipublikasikan atau Task 1 dianggap memenuhi seluruh acceptance criteria.

## Fix round 1

- Memperbaiki validasi entry point ELF executable: entry kini wajib berada pada byte file-backed (`p_filesz`) dari PT_LOAD yang executable, bukan hanya pada rentang memori (`p_memsz`). Fixture regresi juga kini menulis ELF malformed ke disk sebelum validasi.
- `python3 -m unittest tools.test_validate_runtime.ConfiguredRootfsTest.test_executable_elf_entry_must_be_file_backed -v` — 1 tes lulus (`OK`).
- `python3 -m unittest tools.test_prepare_runtime tools.test_validate_runtime -v` — 43 tes lulus, 0 gagal (`Ran 43 tests ... OK`).
- `python3 -m py_compile tools/build_runtime_rootfs.py tools/prepare_runtime.py tools/validate_runtime.py tools/test_prepare_runtime.py tools/test_validate_runtime.py && git diff --check` — exit 0, tanpa output.
- Validasi kedua lock melalui `build.validate_lock` — `runtime-tools-lock.json` lulus dengan 134 pin paket; `runtime-tools-lock-x86_64.json` lulus dengan 134 pin paket.
- Scoped code review dan re-review menyatakan seluruh temuan Important teratasi; tidak ada temuan Critical/Important tersisa. Review tetap mencatat bahwa build rootfs aktual kedua ABI belum terverifikasi.

Blocker build rootfs yang masih tersisa untuk **kedua ABI** (build tidak dijalankan pada round ini):

- `arm64-v8a`: konfigurasi paket di Android/PRoot masih berhenti ketika dpkg membuat backup link (`Permission denied`), sehingga belum ada rootfs terkonfigurasi, smoke test lengkap, atau bukti reproduksibilitas.
- `x86_64`: QEMU dan Docker tidak tersedia di lingkungan ini, sehingga rootfs target tidak dapat dikonfigurasi atau diuji.
