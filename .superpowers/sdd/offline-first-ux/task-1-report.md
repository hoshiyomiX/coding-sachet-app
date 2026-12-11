# Laporan Task 1 — Runtime Resource dan Manifest v2

## Status

**Task 1 memenuhi gerbang penerimaan.** Rootfs kedua ABI berhasil dikonfigurasi, lolos smoke tools serta Codex/helper, dan terbukti reproducible pada dua build per ABI. Persiapan manifest v2 serta validasi terpisah lulus untuk kedua ABI. Resource belum dipublikasikan; APK distribusi dikerjakan pada task berikutnya.

## Perubahan

- Menambahkan lock paket Ubuntu snapshot untuk ARM64 dan x86_64; masing-masing memuat 134 paket dengan versi, arsitektur, URL, SHA-256, dan ukuran.
- Menambahkan builder yang memverifikasi seluruh arsip sebelum konfigurasi offline, memeriksa status/audit dpkg, menjalankan smoke checks, menormalisasi rootfs, dan menghasilkan arsip deterministik.
- Memperbarui persiapan runtime agar menghasilkan manifest v2 dengan identitas bundle, checksum/ukuran/ukuran ekspansi resource, URL berbasis bundle, dan checksum library native.
- Memperluas validator dan tes untuk ABI ELF, dependency dan interpreter, status konfigurasi paket, symlink, kelengkapan Python/CA bundle, serta perilaku builder dan manifest.

## Verifikasi

- Resume 2026-12-11: suite tooling lengkap terbaru lulus 67 tes (`.runtime/task1/current-full-tests.log`). Kedua ABI memiliki cache 134 paket yang terverifikasi; emulator x86_64 tersedia dan dipin. Detail historis di bawah dipertahankan sebagai hasil percobaan terdahulu.
- Codex/helper lolos kontrak versi/help pada pinned base guest kedua ABI (`.runtime/task1/payload-contracts-ipc.log`) dan arsip configured ARM64 (`.runtime/task1/configured-arm-payloads.log`: CONFIGURED_ARM_PAYLOADS_OK) serta x86_64 (`.runtime/task1/configured-x86-payloads.log`: CONFIGURED_X86_PAYLOADS_OK). Filter offline kini mengizinkan socketpair untuk IPC privat Tokio; socket jaringan dan io_uring tetap ditolak, dibuktikan tes kernel.
- Input bootstrap PRoot 5.1.107.105, talloc, dan android-shmem kedua ABI lolos verifikasi checksum, ELF ABI, dan dependency closure. Validator kini mengenali alias `libtalloc.so.2` yang dibuat oleh `ProotRuntime.launch` dari library APK `libtalloc.so`; regresi RED→GREEN.
- Dua build ARM64 setelah normalisasi cache APT terbukti reproducible (`.runtime/task1/build-arm-cache-normalized.log`: REPRODUCIBLE_OK). Kedua arsip berukuran 72.511.193 byte dan memiliki SHA-256 identik `8a2c3d4a1ca5a0cfde509aca87fbb551805da069b69e68ee2f4dfbadca001cac`; hash diperiksa ulang secara independen. Keduanya lolos konfigurasi/audit/exact closure paket, smoke tools, dan validasi ELF/tree. Validator mendukung RUNPATH/RPATH (gconv memakai `$ORIGIN`).
- Persiapan lengkap ARM64 lulus (`.runtime/task1/prepare-arm-final.log`); bundleId `ee448949d28547a8fcdbd865431de6b8aa5c714e9f2f49ae8d242c4898cd8ffd`. Validator terpisah juga lulus (`.runtime/task1/validate-arm-final.log`).
- Persiapan x86_64 lulus memakai ulang arsip double-build yang diverifikasi hash, base, metadata lock, dan tree (`.runtime/task1/prepare-x86-final.log`); main preparation tetap menjalankan smoke payload, manifest, dan validator. BundleId `13d9f22525ceb6ecbfc295c85851fd7ef5aa55f44177db14096121f74092b0b9`. Validator terpisah lulus (`.runtime/task1/validate-x86-final.log`). Suite tooling akhir lulus 67/67 (`.runtime/task1/final-full-tests.log`). Manifest ARM64 dan x86_64 disimpan terpisah di `.runtime/task1/manifest-<abi>.json`; blob besar tetap output lokal.
- Dua build x86_64 terbaru terbukti reproducible (`.runtime/task1/build-x86-cache-normalized.log`: REPRODUCIBLE_OK). Kedua arsip berukuran 73.625.997 byte, SHA-256 identik `8dba907d61be2dcc38841fdf8ee89f63978cd6e67d3940657217b5511965f1aa`, diperiksa ulang secara independen. Konfigurasi/audit/exact closure, smoke tools, dan validator tree/ELF lulus. Percobaan sebelumnya hanya berbeda pada cache APT dan telah diperbaiki.

- `python3 -m unittest tools.test_prepare_runtime tools.test_validate_runtime` — 33 tes lulus.
- `python3 -m unittest tools.test_release_signing` — 4 tes lulus.
- `python3 -m py_compile tools/build_runtime_rootfs.py tools/prepare_runtime.py tools/validate_runtime.py tools/test_prepare_runtime.py tools/test_validate_runtime.py` dan `git diff --check` — lulus.
- Kedua lock lolos validasi; masing-masing memiliki 134 pin paket.
- Seluruh 134 arsip paket ARM64 yang tersedia cocok dengan ukuran, SHA-256, serta metadata Package/Version/Architecture pada lock.

## Riwayat batasan dan risiko (status awal, diperbarui pada resume di atas)

- Percobaan persiapan ARM64 berhenti karena unduhan PRoot yang dipin pada lock lama menghasilkan HTTP 404.
- Percobaan terpisah untuk konfigurasi rootfs ARM64 menggunakan input paket terverifikasi berhenti saat dpkg gagal membuat backup link (`Permission denied`) di lingkungan Android/PRoot. Karena itu tidak ada bukti rootfs terkonfigurasi, smoke test lengkap, atau reproduksibilitas build.
- Build x86_64 tidak dijalankan karena QEMU dan Docker tidak tersedia di lingkungan ini.
- Pada percobaan awal, 14 tes APK tidak dapat membuat fixture karena AAPT2 belum ditemukan. Setelah memakai SDK dan AAPT2 yang tersedia di worktree audit-fixes, suite penuh `ANDROID_HOME=<sdk> AAPT2=<aapt2> python3 -m unittest discover -s tools -p 'test_*.py' -v` lulus: 50 tes, 0 gagal.

Batasan historis di atas sudah teratasi oleh verifikasi resume. Publikasi resource dan matriks APK tetap mengikuti task berikutnya; kesiapan sandbox perangkat belum disimpulkan dari smoke host.

## Fix round 1

- Memperbaiki validasi entry point ELF executable: entry kini wajib berada pada byte file-backed (`p_filesz`) dari PT_LOAD yang executable, bukan hanya pada rentang memori (`p_memsz`). Fixture regresi juga kini menulis ELF malformed ke disk sebelum validasi.
- `python3 -m unittest tools.test_validate_runtime.ConfiguredRootfsTest.test_executable_elf_entry_must_be_file_backed -v` — 1 tes lulus (`OK`).
- `python3 -m unittest tools.test_prepare_runtime tools.test_validate_runtime -v` — 43 tes lulus, 0 gagal (`Ran 43 tests ... OK`).
- `python3 -m py_compile tools/build_runtime_rootfs.py tools/prepare_runtime.py tools/validate_runtime.py tools/test_prepare_runtime.py tools/test_validate_runtime.py && git diff --check` — exit 0, tanpa output.
- Validasi kedua lock melalui `build.validate_lock` — `runtime-tools-lock.json` lulus dengan 134 pin paket; `runtime-tools-lock-x86_64.json` lulus dengan 134 pin paket.
- Scoped code review dan re-review menyatakan seluruh temuan Important teratasi; tidak ada temuan Critical/Important tersisa. Review tetap mencatat bahwa build rootfs aktual kedua ABI belum terverifikasi.

Blocker build rootfs pada akhir fix round 1 (status historis sebelum resume):

- `arm64-v8a`: konfigurasi paket di Android/PRoot masih berhenti ketika dpkg membuat backup link (`Permission denied`), sehingga belum ada rootfs terkonfigurasi, smoke test lengkap, atau bukti reproduksibilitas.
- `x86_64`: QEMU dan Docker tidak tersedia di lingkungan ini, sehingga rootfs target tidak dapat dikonfigurasi atau diuji.
