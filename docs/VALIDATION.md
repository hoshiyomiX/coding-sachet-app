# Validation record

Lingkungan: Android ARM64 / Termux, JDK 21. Tidak ada API key pengguna yang dibaca atau dipakai. Tahap F (APK/CI) belum dijalankan.

## Bukti yang telah diperoleh

- `tools/prepare_runtime.py`: lima arsip terpin dalam `runtime-lock.json` lolos SHA256; rootfs/Codex assets dan native PRoot/dependensi berhasil disiapkan.
- `tools/runtime_probe.py`: binary nyata mengembalikan `codex-cli 0.174.0`; app-server initialize berhasil di PRoot, platform `linux`, `aarch64`, CODEX_HOME terisolasi.
- `tools/stream_probe.py`: request `/responses`, `stream=true`, delta `SACHET_STREAM_OK`, `turn/completed=completed`; `thread/resume` mempertahankan thread ID. Ini memakai fixture HTTP lokal, bukan endpoint produksi.
- `tools/stream_probe.py --interrupt`: **PASS real turn/interrupt -> turn/completed status interrupted**. Probe menunggu `turn/started` sebelum mengirim interrupt; aplikasi memiliki fallback disconnect jika interrupt tidak selesai dalam 10 detik.
- Uji core akhir: **14/14 PASS, 0 failures, 0 errors**; mencakup validasi endpoint, kerahasiaan konfigurasi, path/ZIP traversal, snapshot byte biner, restore konflik isi/mode/direktori, RPC out-of-order, approval, error, timeout, dan disconnect.
- Kompilasi Kotlin aplikasi awal: `:app:compileDebugKotlin` BUILD SUCCESSFUL. `processDebugResources` dikecualikan karena SDK build-tools host x86 tidak berjalan di Termux ARM64; aplikasi tidak mengacu ke resource R. Ini bukan bukti assembly/install APK.

Perintah verifikasi akhir beserta output disimpan lokal dalam `.runtime/validation-gradle.log`; file tersebut diabaikan git. Pengujian tambahan mencakup executable bit dan konflik direktori sebelum restore.

```text
CoreTest: tests="14" skipped="0" failures="0" errors="0"
:core:test
:app:compileDebugKotlin
BUILD SUCCESSFUL in 1m 50s
```

## Belum dapat disertifikasi

**Blocker tahap A: command sandbox belum berfungsi di perangkat ini.** Probe Codex `--tool` gagal menghasilkan marker workspace, dengan exit code tool 101 dan pesan `bubblewrap is unavailable`. Untuk membedakan dependensi hilang dari batas OS, bubblewrap 0.9.0-1ubuntu0.3 dipasang di guest probe terisolasi. `bwrap --version` berhasil; eksekusi langsung sandbox kemudian menghasilkan:

```text
BWRAP_EXIT 1
bubblewrap 0.9.0
bwrap: Can't read /proc/sys/kernel/overflowuid: Permission denied
```

Ini membuktikan kendala akses kernel/proc pada lingkungan ini; penyebab pencarian bubblewrap oleh Codex masih perlu ditelusuri tersendiri. Tidak ada klaim semua kernel Android memiliki perilaku yang sama. Tidak ada fallback tanpa sandbox yang diaktifkan. Keputusan runtime berikutnya membutuhkan perangkat/kernel kompatibel untuk uji, atau persetujuan perubahan rancangan isolasi. Implementasi source A–E tersedia, tetapi acceptance A–E secara end-to-end **belum selesai**.

- Respons live Xingchi: membutuhkan key dan model milik pengguna; tidak dapat dibuktikan dari homepage atau katalog model.
- Uji APK: rendering UI, IME/rotation, SAF ZIP, Keystore di perangkat, foreground notification, process death/background OEM, install Android 10+ dan runtime dari nativeLibraryDir aplikasi sendiri. Probe Termux membuktikan runtime di UID Termux, bukan UID aplikasi yang belum diinstal.
- Dukungan command sandbox di bawah PRoot gagal pada probe perangkat ini; jangan menganggap keberhasilan handshake/streaming sebagai bukti eksekusi tool.
- Simulasi server request approval diuji di core; approval native, interrupt saat tool aktif dan reconnect setelah process kill masih membutuhkan acceptance test APK. Interrupt pada turn Responses yang masih berjalan telah lulus probe nyata.

## Acceptance test setelah tahap F

1. Pasang APK ARM64 pada perangkat bersih, jalankan instalasi runtime, ulangi dengan storage rendah/instalasi terputus.
2. Simpan URL/key/model, tutup proses, buka kembali; key dapat dipakai namun tidak muncul di log/backup/config TOML.
3. Test Responses sukses/gagal/offline; verifikasi dot tidak hijau hanya karena handshake/katalog sukses.
4. Task menambah, mengubah dan menghapus file; cek preview, approval, Stop dan snapshot. Ubah file setelah task: restore wajib menolak konflik.
5. Background/rotate/kill aplikasi selama streaming; riwayat parsial bertahan, tidak ada retry otomatis atau dua task paralel.
6. Uji sandbox dengan command sederhana sebelum proyek nyata. Jika kernel menolak, tampilkan kegagalan; jangan menambahkan fallback tanpa sandbox secara diam-diam.
