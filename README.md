# Coding Sachet

Standalone coding assistant Android: Kotlin + Compose Foundation, PRoot Ubuntu per ABI, dan Codex CLI app-server melalui JSON RPC stdio. Provider bawaan di formulir adalah `https://api.xingchiapi.com`; engine adalah Codex, bukan OpenCode. Repositori ini terpisah dari proyek lama `coding-sachet`.

**Status: source MVP A–E telah diimplementasikan, acceptance end-to-end terblokir pada sandbox command di perangkat uji.** Bubblewrap gagal membaca `/proc/sys/kernel/overflowuid` (Permission denied). Chat streaming berhasil; task coding yang mengeksekusi command belum terbukti bekerja. Rincian dan bukti ada di `docs/VALIDATION.md`.

## Fitur A–E

- Runtime terpin dan diverifikasi SHA256; pemasangan staging, pemeriksaan ABI dan ruang kosong.
- UI gelap terinspirasi palet z.ai, composer membulat, drawer proyek/riwayat, Files, Changes, dan aktivitas agent yang dapat dilipat. Tidak memakai Material3.
- Startup Base URL + API key tersembunyi; Android Keystore AES-GCM, DataStore, model katalog atau manual, pengaturan dapat diubah. URL tidak otomatis ditambah `/v1`.
- Handshake, thread baru/resume, streaming delta, approval accept sekali/decline, Stop, reconnect manual. Hanya satu task aktif; tidak mengulang request otomatis.
- Proyek privat, impor ZIP ke proyek kosong, viewer, perbandingan isi file, snapshot sebelum task, restore yang menolak konflik setelah task. Stop tidak melakukan undo.
- Foreground service, wake lock terbatas, riwayat atomik, teks parsial dipertahankan, penanda task terputus, batas storage/output/riwayat, dan deteksi offline.

Dot hijau membutuhkan bridge siap dan bukti streaming Responses; berkedip selama streaming. Merah menandakan koneksi gagal, abu-abu belum diketahui/connecting. Katalog model HTTP 200 tidak memverifikasi kompatibilitas Responses.

## Prasyarat dan batas MVP

Android 10+ ARM64 (`arm64-v8a`) atau Intel/AMD 64-bit (`x86_64`), sideload, tanpa root. Runtime berisi Ubuntu base dan Codex 0.174.0 sesuai ABI APK. Tidak tersedia ABI 32-bit karena binary Codex terpin hanya mendukung dua arsitektur tersebut. x86_64 belum diuji pada perangkat Android nyata. Tombol Setup coding tools mengunduh git, curl, CA certificates, Python, ripgrep, patch dan bubblewrap; membutuhkan internet. Sediakan setidaknya 1 GiB kosong untuk pemasangan; kebutuhan total meningkat mengikuti proyek dan paket.

`targetSdk=28` disengaja untuk eksperimen sideload yang mengeksekusi guest binary di direktori privat; `minSdk=29` dan compile SDK 36. Ini menghasilkan peringatan Gradle dan bukan konfigurasi distribusi Play Store. Jangan menaikkan target tanpa mengganti serta menguji strategi eksekusi runtime. Kompatibilitas instalasi dan kebijakan OEM tetap harus diuji lewat APK tahap F.

PRoot bukan batas keamanan. Codex memakai sandbox `workspace-write` / approval `on-request`, dan `read-only` untuk test provider; sandbox tidak dinonaktifkan otomatis. Dukungan sandbox/kernel Android harus lulus probe dan uji APK sebelum aplikasi dipakai untuk proyek bernilai. Jangan memasukkan rahasia ke workspace atau prompt; aplikasi tidak dapat menjamin provider tidak menerima file yang dibaca agent.

Snapshot mencakup file reguler dan executable bit, tidak mencakup `.git`, symlink, atau direktori kosong. Diff MVP menampilkan isi sebelum/sesudah, bukan hunk Git. Restore preflight menolak perubahan isi/mode dan konflik path; kegagalan I/O saat penulisan tetap dapat menghasilkan restore parsial. Task yang mati tanpa baseline akhir tidak dapat direstore otomatis. Tidak ada terminal interaktif, editor penuh, preview web, login GitHub, atau build Android di dalam aplikasi.

Metadata sesi menggunakan JSON privat dengan `AtomicFile` (maksimum 100 sesi, 8 MiB/sesi), bukan Room: format kecil ini menjaga penulisan atomik tanpa migrasi basis data pada MVP. Snapshot menyalin maksimum 100 MiB data/task; batas total 512 MiB diperiksa sebelum task. Hash akhir disimpan atomik di snapshot (metadata dibatasi 100 MiB) sebelum referensinya disimpan ke sesi, sehingga proyek dengan banyak file tidak menghabiskan batas JSON percakapan. Baseline inline dari sesi lama tetap didukung. ZIP maksimum 100 MiB/20.000 entry, viewer 1 MiB, task 15 menit. Drawer riwayat menyediakan hapus chat dan cleanup snapshot dengan konfirmasi; cleanup hanya menghapus snapshot yang tidak dirujuk sesi tersimpan dan dibatalkan bila ada sesi yang tidak dapat dibaca. File proyek tidak dihapus. Tidak ada cleanup otomatis.

## Persiapan dan pemeriksaan

Gunakan JDK 21, Android SDK platform 36, dan Gradle wrapper 8.13. Python 3.11+ dan curl diperlukan untuk persiapan runtime. Unduhan runtime/cache/binary tidak dimasukkan ke git.

```sh
python tools/prepare_runtime.py
./gradlew -PcoreOnly :core:test
./gradlew :app:compileDebugKotlin
python3 -m unittest discover -s tools -p 'test_*.py' -v
```

Tes Python memakai manifest APK biner hasil kompilasi Android SDK platform 36/build-tools 35.0.0 dan memanggil `aapt2` sebenarnya. Setel `ANDROID_HOME` atau `ANDROID_SDK_ROOT`; `AAPT2`/`--aapt2` dapat menunjuk executable pengganti pada host ARM64. Verifier membandingkan versi manifest APK dengan metadata Gradle dan nomor build.

Pada host Android/Termux dengan proot tersedia, probe berikut memakai runtime nyata dan provider fixture lokal tanpa kredensial pengguna:

```sh
python tools/runtime_probe.py
python tools/stream_probe.py
python tools/stream_probe.py --interrupt
python tools/stream_probe.py --tool
```

Lihat `docs/VALIDATION.md` untuk bukti dan keterbatasan pengujian. Workflow `.github/workflows/android-build.yml` menjalankan matrix `arm64-v8a` dan `x86_64` pada push ke main atau workflow_dispatch. Setiap job menyiapkan runtime khusus ABI, menjalankan tes core, membangun APK split tanpa universal APK, lalu memeriksa ABI ELF, checksum runtime, dan versi APK. Prerelease diterbitkan hanya setelah kedua job berhasil, dengan tag `v0.1.0-dev.N`, judul `Coding Sachet #N`, dan `versionCode=N` (nomor run workflow). Asset: `coding-sachet-0.1.0-dev.N-arm64-v8a.apk`, `coding-sachet-0.1.0-dev.N-x86_64.apk`, serta `SHA256SUMS.txt`. Unduh dari Releases pada repo privat menggunakan akun yang memiliki akses.

Untuk build satu ABI secara lokal, pasangkan parameter persiapan dan Gradle:

```sh
python tools/prepare_runtime.py --abi x86_64
./gradlew :core:test :app:assembleDebug -PruntimeAbi=x86_64 -PbuildNumber=4
python tools/verify_apk.py app/build/outputs/apk/debug/app-x86_64-debug.apk --abi x86_64 --build-number 4
```

Default lokal adalah ARM64. Jangan memakai assets hasil persiapan ABI lain; installer dan verifikasi CI menolak ketidakcocokan. APK debug ini untuk pengujian; blocker sandbox yang tercatat belum terselesaikan. Signing debug dapat berubah antar-run CI, sehingga upgrade bisa memerlukan backup dan uninstall. Tidak ada release produksi atau signing key pribadi yang disertakan.

Untuk menguji Xingchi, masukkan key dan model yang memang tersedia di akun melalui Settings, sesuaikan path Base URL jika diwajibkan provider, kemudian Test connection. Jangan commit key atau mengirimkannya melalui chat. Model pada fixture hanyalah nama untuk pengujian protokol, bukan rekomendasi model Xingchi.
