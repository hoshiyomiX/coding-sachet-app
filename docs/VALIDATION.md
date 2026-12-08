# Validation record

## Navigasi APK, Provider dan Logcat — 9 Desember 2026

- **123 tes core, 4 tes ProviderApi dan 14 tes tooling Python lulus** setelah perbaikan review, tanpa failure/error/skip. `:core:test :app:testDebugUnitTest :app:compileDebugKotlin :app:assembleRelease --offline` berhasil dalam 3 menit 36 detik (80 task, 19 dieksekusi), termasuk R8/resource shrinking. APK fixture unsigned berukuran 2.853.950 byte, tanpa assets runtime distribusi; hasil ini membuktikan build, bukan acceptance perangkat.
- Regresi core mencakup idle Ready, status error native dengan debug teredaksi, konfigurasi tanpa model, permintaan native tanpa cache kemampuan, isolasi uji Provider, draft per sesi, pilihan proyek, urutan Back, hasil katalog yang terlambat, dan batas rekaman Logcat.
- Lima temuan Important dari satu review independen direproduksi RED→GREEN: draft baru saat penulisan tertahan, metadata gagal menghalangi aksi lifecycle, Simpan Provider menghapus model lama/thread yang masih cocok, file atomik `.new` melewati retensi, dan fallback penghapusan chat membuka history tersembunyi. Tidak ada temuan Critical atau Minor yang ditunda. Metadata hanya dimuat untuk pilihan/send yang memerlukannya; model/endpoint yang berubah tetap membatalkan asosiasi thread. Startup menghapus `.new` yatim dan ruang pengganti atomik masuk batas total 6 MiB; sesi lama terlama dapat dilepas untuk menyediakan ruang tersebut.
- `tools/chat_management_probe.py --model-optional` lulus terhadap Codex 0.174.0 aarch64 nyata di PRoot. Config dan `thread/start` tidak menetapkan model; runtime memilih default `gpt-6.2-sol`. `model/list` dan `collaborationMode/list` dimuat otomatis. Revert/resend pada thread yang sama, penghapusan konteks prompt lama, pemulihan setelah restart, lifecycle dan pelestarian workspace tetap lulus, dengan tiga request fixture Responses lokal.
- Logcat dimulai dari Application sebelum engine, membaca buffer main/crash untuk UID/PID dan awal sesi sendiri. Kebijakan penerimaan menyimpan metadata event yang diizinkan, tipe exception dan frame stack; body percakapan, key, header otorisasi, output tool dan pesan pihak ketiga tidak disimpan. Header awal dan bagian terbaru dibatasi 2 MiB per sesi, tiga sesi, dengan penanda truncation/repetition. Recording baru dinyatakan setelah event awal diterima; izin/timeout/EOF/storage failure menampilkan kegagalan.
- Perubahan ini memakai dependency runtime yang sudah ada; dependency tes Kotlin/JUnit ditambahkan untuk menguji ProviderApi dengan OkHttp produksi dan batas HTTP terkontrol. Tidak ada kredensial pengguna atau endpoint produksi yang dipakai.

Acceptance perangkat yang masih diperlukan untuk perubahan ini:

1. Buka APK dingin, pastikan sesi Logcat berisi header dan `app_start` sebelum aktivitas engine. Rotate, pindah halaman, background dan buka kembali: sesi proses tetap sama. Kill lalu buka kembali: sesi baru muncul dan maksimum tiga file dipertahankan.
2. Reproduksi bug dengan URL/key uji dan marker prompt/output rahasia. Simpan/bagikan `.log` dari Diagnostik: metadata metode/kode/durasi dan stack relevan tersedia, marker/key/body aplikasi lain tidak ada. Uji penolakan izin/pembaca berhenti/storage penuh; UI tidak boleh mengklaim sedang merekam.
3. Uji drawer dengan riwayat panjang: Arsip/Pengaturan tetap terjangkau, proyek `connection-check` tidak ditampilkan dan file lamanya tetap ada. Memilih proyek berulang tidak membuat chat baru. Back menutup dialog/drawer, lalu subhalaman Settings atau Berkas/Perubahan, sebelum keluar dari chat.
4. Uji 360/390/412 dp, tablet, font besar, TalkBack dan IME. Header panjang terpotong dengan wajar, composer dan tombol Kirim/Stop dapat dijangkau, kontrol minimal 48 dp, pilihan bertanda terpilih dan tema bertahan setelah restart.
5. Ketik draft lalu buka Pengaturan/Berkas/chat lain, rotate dan tutup/buka proses; draft tersimpan pada chat yang tepat, termasuk input baru selama storage tertahan. Hapus chat aktif saat history lama `connection-check`/arsip ada: fallback tetap memakai chat/proyek yang terlihat dan sesuai. Regresi revert/resend dan pemulihan riwayat tetap wajib lulus.
6. Provider hanya menampilkan Base URL, key, Uji/Simpan dan daftar model pasif lengkap tanpa pencarian/pilihan. Katalog otomatis mengikuti kredensial terbaru. Uji nilai yang belum disimpan tidak mengubah provider tersimpan, thread, transcript, runtime atau workspace. Simpan endpoint yang sama mempertahankan model lama dan thread; mengganti endpoint/model membatalkan asosiasinya. Tanpa model chat yang diketahui, Responses dilaporkan belum diuji.
7. Idle/Stop/disconnect normal menampilkan Ready; aktivitas nyata menampilkan Menghubungkan/Memproses/Streaming dan kegagalan tampil merah di konteks tindakan. Native tidak didukung harus dicoba dan mengembalikan debug metode/kode, tanpa tombol pemuatan kemampuan atau emulasi.

Build/JVM/probe Termux tidak membuktikan izin Logcat UID APK, render layout, IME/Back/TalkBack, process death Android atau kompatibilitas provider produksi. Tidak ada instalasi, signing distribusi, merge atau push untuk tugas ini. Batas kernel sandbox PRoot di bawah tetap berlaku.

## Pengelolaan chat — 8 Desember 2026

- **103 tes core lulus**, tanpa failure/error/skip, sesudah perbaikan review. Regresi mencakup migrasi metadata, pin/arsip/pengurutan, batas clipboard UTF-8, identitas turn native, lifecycle, pagination pencarian, serta revert/resend dan pemulihannya ketika RPC atau penyimpanan gagal.
- **Kompilasi debug dan assembly release offline berhasil** pada worktree terisolasi melalui `:core:test :app:compileDebugKotlin :app:assembleRelease` dengan AAPT2 lokal, termasuk R8/resource shrinking (3 menit 22 detik; 71 task, 11 dieksekusi). APK fixture lokal unsigned, berukuran 2.780.898 byte, dan belum berisi assets runtime distribusi; hasil ini membuktikan build, bukan instalasi APK.
- **14 tes Python lulus** melalui `python3 -m unittest discover -s tools -p 'test_*.py' -v`, dengan `AAPT2` dan `ANDROID_HOME` menunjuk SDK/AAPT2 lokal.
- Review independen menemukan empat masalah yang direproduksi dan diperbaiki melalui regresi RED→GREEN: koneksi proyek lain dipakai ulang setelah aksi history, hasil pencarian lama menimpa transcript atau asosiasi thread yang lebih baru, event turn yang dihapus diterima sebelum respons resend, dan timeout resend tanpa penanda pemulihan. Regresi tambahan membuktikan kegagalan menyimpan completion tetap memblokir pengiriman; turn asing/aktif dan perubahan konteks ditolak selama pemulihan.
- `tools/chat_management_probe.py` lulus terhadap **Codex 0.174.0 Linux aarch64** nyata di PRoot: rename, pencarian judul, arsip/pulihkan/hapus, revert dan resend pada thread yang sama, prompt yang dihapus tidak masuk konteks resend, dan file workspace tetap utuh. Setelah restart app-server, turn resend beserta prompt/jawaban dapat dibaca kembali tanpa request model tambahan. Probe memakai CODEX_HOME/workspace baru dan fixture Responses SSE lokal tanpa kredensial pengguna. Probe juga menguji koneksi baru sebelum revert; thread harus di-resume sebelum operasi tersebut.
- Hasil probe: `revert_same_thread=true`, `resend_context_excludes_removed_prompt=true`, `resend_recovery_after_restart=true`, `native_lifecycle=true`, `workspace_preserved=true`, dengan tiga request Responses. Jalankan ulang melalui `python3 tools/chat_management_probe.py --rootfs /path/to/extracted/rootfs`; hasil JSON ditulis pada subdirektori unik `.runtime/chat-management-probe/`.
- Tujuh pemeriksaan kemampuan native juga diverifikasi terhadap runtime nyata tanpa mutasi thread: enam operasi dengan `threadId` wajib mengembalikan validasi field yang hilang, sedangkan `thread/list` mengembalikan daftar. Pemeriksaan tidak memakai request provider.
- Pencarian native hanya memetakan thread yang sudah dimiliki riwayat APK. Thread asing tidak diimpor karena path guest `/workspace` tidak mengidentifikasi proyek lokal dengan aman.

Pengujian ini belum membuktikan interaksi APK pada perangkat: clipboard sistem,
layout, IME, aksesibilitas, process death pada UID aplikasi, dan provider produksi
masih memerlukan acceptance perangkat. Batas sandbox PRoot yang dicatat di bawah
tetap berlaku; probe tidak memakai fallback tanpa sandbox.

## Option A — antarmuka bergaya Z.ai

- Acuan berasal dari CSS/JS publik frontend `prod-fe-1.2.82`, bukan screenshot browser: palet gelap/terang, composer bersudut 24 dp, batas konten 712 dp, serta gutter 12–16 dp diterapkan ke Compose native.
- Parser Markdown streaming dan kebijakan follow diuji bersama lima regresi review tambahan; **75 tes core lulus**, tanpa failure/error/skip. Kompilasi debug offline berhasil. Tidak ada dependency baru, WebView, atau unduhan font.
- Review independen menemukan lima masalah penting: anggaran tinggi composer saat IME aktif, jawaban klarifikasi yang hilang saat item keluar dari komposisi, kehilangan teks pada fence Markdown, opsi pertanyaan terpotong, dan urutan tool terhadap jawaban assistant. Perbaikan memakai kebijakan layout/state/order yang diuji di JVM serta pilihan native yang dapat membungkus penuh; hasil pengukuran Compose tetap memerlukan pengujian perangkat.
- Tiga kekurangan minor masih ditunda: composer empty-state tetap di bawah, emphasis Markdown belum diformat, dan label history belum selalu menampilkan konteks proyek.
- Verifikasi akhir sesudah perbaikan review: **14 tes Python lulus** dan `:core:test :app:assembleRelease --offline` berhasil dalam 3 menit 15 detik, termasuk R8/resource shrinking. APK lokal merupakan fixture unsigned tanpa assets runtime yang disiapkan; belum membuktikan acceptance perangkat atau distribusi runtime lengkap.
- Shell, drawer, composer, menu native dan percakapan memakai komponen Compose; kontrak RPC Codex dipertahankan. Font menggunakan sans sistem Android. Kesetaraan piksel, IME, pembaca layar dan viewport 360/390/412 dp belum diverifikasi pada perangkat.

## Native coding chat — verifikasi lokal

- Suite terbaru: **66 tes core lulus**, tanpa failure/error/skip; **14 tes Python lulus** dengan SDK/AAPT2 lokal. Kompilasi Android debug berhasil. Seluruh Gradle berjalan `--offline`; tidak ada unduhan dependency/runtime.
- Assembly release terakhir setelah perbaikan review berhasil (`:core:test :app:assembleRelease`, 3 menit 18 detik), termasuk R8 dan resource shrinking. APK lokal ini unsigned dan tidak berisi assets runtime Ubuntu/Codex; hasil ini membuktikan assembly, bukan APK distribusi atau acceptance perangkat.
- Satu review independen menemukan enam masalah penting. Regresi RED→GREEN mencakup `options: null` pada pertanyaan native, resume thread sebelum compact, reset konfigurasi ke chat provider baru, validasi metadata sebelum mutasi transcript, redaksi key yang terbelah antar-delta, dan pembersihan tool saat perpindahan chat.
- Kontrak mode experimental diperiksa terhadap source Codex `rust-v0.174.0`; payload dan alur engine diuji dengan proses protokol terkontrol. Ini belum merupakan acceptance native runtime, provider langsung, atau interaksi UI pada perangkat.

Lingkungan audit/perbaikan: Android ARM64 / Termux, JDK 21, 7 Desember 2026. Tidak ada API key pengguna yang dibaca atau dipakai.

## Verifikasi perbaikan audit

- **55 tes core lulus, 0 gagal/error/skip.** Tes menjalankan EngineController, RPC, SessionStore, dan Workspace produksi. Fake process/provider hanya menggantikan batas proses/Android yang tidak tersedia di JVM.
- Regresi meliputi ZIP staging dan hidden data, Stop saat launch/snapshot/turn-start/import, cleanup proses saat cancellation, EOF/frame rusak/frame terlalu besar, disk penuh, checkpoint streaming, anggaran byte JSON Unicode/escaping, thread sementara/resume hilang, completion sebelum balasan turn-start, transisi file/direktori, diff mode, batas sesi, referensi snapshot bersama, symlink, dan siklus active/idle wake lock.
- **`:app:compileDebugKotlin` lulus beserta `processDebugResources`**, tanpa pengecualian task resource. SDK platform 36/build-tools 35.0.0 diperoleh dari arsip SDK resmi. Karena executable SDK Linux x86_64 tidak berjalan di Termux ARM64, kompilasi lokal memakai AAPT2 native Termux melalui `-Pandroid.aapt2FromMavenOverride=/path/to/native/aapt2`; pengganti ini hanya konfigurasi lokal, bukan perubahan CI.
- **10 tes Python verifier lulus.** Fixture APK memiliki manifest biner yang benar-benar dikompilasi AAPT2. Tes kedua ABI memverifikasi bahwa versi manifest dan metadata harus sama; manifest hilang, duplikat, rusak, atau >2 MiB ditolak. Runtime fixture berisi header ELF sintetis: ini membuktikan perilaku verifier, bukan eksekusi runtime Android.
- Verifier mendelegasikan pembacaan manifest biner kepada Android SDK `aapt2 dump badging`, dengan batas input manifest 2 MiB dan timeout 30 detik. `AAPT2`, `--aapt2`, atau SDK build-tools 35.0.0 menentukan executable. Tes Python juga membutuhkan platform 36 dan AAPT2.
- CI menjalankan tes Python sebelum persiapan runtime. Perbaikan audit sudah digabung dan dipush ke `main` pada commit `7988feb`; hasil kompilasi Kotlin lokal tidak membuktikan instalasi atau acceptance APK hasil perbaikan.

Review independen menemukan empat celah tambahan yang sudah direproduksi dan diperbaiki melalui siklus tes RED→GREEN: kegagalan snapshot task berikutnya mengubah baseline task sebelumnya, deadlock dua pemilik shutdown pada dispatcher immediate, timeout RPC/owner cancellation tanpa cleanup, dan metadata completion proyek besar yang menghabiskan batas sesi. Regresi memakai quota file sparse, dispatcher main immediate dengan penutupan proses yang ditahan, waktu virtual untuk ketiga request pembuka task, serta 20.000 file nyata dengan percakapan Unicode mendekati 7 MiB. Penulisan gagal juga diuji melalui SessionStore produksi dengan kegagalan I/O pada batas writer atomik; kegagalan rename baseline dan kegagalan commit sesi sesudah baseline ditulis mempertahankan file sesi terakhir.

Hash completion baru disimpan di `after.json` dalam direktori snapshot melalui write/fsync/atomic rename sebelum flag referensinya disimpan ke sesi. Metadata ini dibatasi 100 MiB terpisah dari batas sesi 8 MiB; hash inline dari sesi lama tetap dapat dipakai. Gagal menulis baseline tidak boleh mengaktifkan restore. Gagal menyimpan sesi setelah baseline berhasil ditulis mempertahankan file sesi terakhir; setelah restart flag yang belum tersimpan tidak dapat mengaktifkan restore.

Perintah yang digunakan (setel `AAPT2` pada host dengan executable pengganti; pada SDK Linux biasa tidak diperlukan):

```sh
python3 -m unittest discover -s tools -p 'test_*.py' -v
./gradlew :core:test :app:compileDebugKotlin --offline --console=plain
git diff --check
```

## Verifikasi perubahan signing CI

- Empat tes penyiapan keystore lulus: decode base64 mempertahankan bytes dengan permission `0600`, setiap secret wajib tersedia, base64 rusak/kosong ditolak, dan file keystore yang sudah ada tidak ditimpa. Total tes Python saat ini 14 (10 verifier APK dan 4 signing).
- Workflow lolos `actionlint` v1.7.7. CI memverifikasi kedua varian APK dengan verifier runtime/versi, memeriksa signature release melalui Android SDK `apksigner`, mencocokkan fingerprint dengan keystore, dan menolak manifest debuggable sebelum upload.
- Build lokal `:core:test :app:assembleDebug :app:assembleRelease` berhasil dengan keystore RSA sementara khusus pengujian. APK release ARM64 lolos `apksigner verify`, fingerprint cocok dengan sertifikat key uji, dan manifest tidak debuggable. Key uji dihapus sesudah tes. APK lokal ini tidak memuat assets runtime yang disiapkan CI, sehingga hanya membuktikan assembly/signing; ini bukan APK distribusi atau bukti runtime/perangkat. Hasil 55 tes core tetap tanpa gagal/error/skip.
- Pada pemeriksaan awal signing, repository Actions secrets belum tersedia. Sesudahnya keystore release dibuat dan empat secrets dipasang; run main #8 (`47814546875`, commit `48c25f2`) terpicu dan langkah persiapan signing berhasil pada kedua ABI. Catatan ini bukan klaim minify atau acceptance perangkat untuk build tersebut.

## Minify release

Release mengaktifkan `isMinifyEnabled`, `isShrinkResources`, default `proguard-android-optimize.txt`, serta optimized resource shrinking AGP 8.13. Pengaturan ini tidak bergantung pada environment signing; debug tetap tidak diminify. CI mewajibkan `mapping.txt` nonkosong dan mengunggahnya per ABI dengan retensi 90 hari. Pemeriksaan ABI/runtime/versi/signature APK tetap berlaku.

Pemeriksaan task graph sebelum perubahan gagal dengan `Release code shrinking is disabled`, sehingga regresi konfigurasi terdeteksi pada keadaan semula. Pengujian APK minified memeriksa signature, manifest non-debuggable, header compiler R8 pada mapping, dan adanya nama kelas yang benar-benar berubah. Assembly lokal tidak membuktikan perilaku APK minified pada perangkat; acceptance perangkat di bawah tetap diperlukan.

Build lokal `:core:test :app:assembleDebug :app:assembleRelease` berhasil dengan R8 dan keystore sementara khusus tes. Task `minifyReleaseWithR8`, `convertShrunkResourcesToBinaryRelease`, dan `optimizeReleaseResources` berjalan; mapping membuktikan 3.335 nama kelas berubah. APK release fixture berukuran 2.649.934 byte (DEX 2.372.236 byte), dibanding fixture lokal sebelum minify 21.308.793 byte. Fixture tidak berisi runtime Ubuntu/Codex, sehingga ukuran ini bukan ukuran APK distribusi CI. Signature v2 valid, fingerprint cocok dengan key uji, manifest tidak debuggable, dan key uji dihapus sesudah pengujian. Review konfigurasi independen tidak menemukan masalah; acceptance perangkat untuk APK minified belum dilakukan.

## Riwayat build APK sebelum perbaikan

Pada baseline `8107fe3`, workflow run `47648651630` / build #5 berhasil untuk `arm64-v8a`, `x86_64`, dan publikasi prerelease `v0.1.0-dev.5` dengan kedua APK serta `SHA256SUMS.txt`. Ini bukti build/packaging baseline, bukan bukti build branch perbaikan atau pengujian runtime di kedua perangkat.

## Bukti runtime dan core sebelum audit

- `tools/prepare_runtime.py`: lima arsip terpin dalam `runtime-lock.json` lolos SHA256; rootfs/Codex assets dan native PRoot/dependensi berhasil disiapkan.
- `tools/runtime_probe.py`: binary nyata mengembalikan `codex-cli 0.174.0`; app-server initialize berhasil di PRoot, platform `linux`, `aarch64`, CODEX_HOME terisolasi.
- `tools/stream_probe.py`: request `/responses`, `stream=true`, delta `SACHET_STREAM_OK`, `turn/completed=completed`; `thread/resume` mempertahankan thread ID. Ini memakai fixture HTTP lokal, bukan endpoint produksi.
- `tools/stream_probe.py --interrupt`: **PASS real turn/interrupt -> turn/completed status interrupted**. Probe menunggu `turn/started` sebelum mengirim interrupt; aplikasi memiliki fallback disconnect jika interrupt tidak selesai dalam 10 detik.
- Uji core awal sebelum audit: **14/14 PASS, 0 failures, 0 errors**; mencakup validasi endpoint, kerahasiaan konfigurasi, path/ZIP traversal, snapshot byte biner, restore konflik isi/mode/direktori, RPC out-of-order, approval, error, timeout, dan disconnect. Regresi audit di atas memperluas cakupan ini.
- Kompilasi Kotlin aplikasi awal: `:app:compileDebugKotlin` BUILD SUCCESSFUL. `processDebugResources` dikecualikan karena SDK build-tools host x86 tidak berjalan di Termux ARM64; aplikasi tidak mengacu ke resource R. Ini bukan bukti assembly/install APK.

Catatan verifikasi awal disimpan lokal dalam `.runtime/validation-gradle.log`; file tersebut diabaikan git. Kutipan berikut adalah hasil historis sebelum perbaikan, bukan jumlah tes branch saat ini:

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

## Acceptance APK yang masih diperlukan

1. Pasang APK ARM64 pada perangkat bersih, jalankan instalasi runtime, ulangi dengan storage rendah/instalasi terputus.
2. Simpan URL/key, pilih model per chat, tutup proses, buka kembali; key dapat dipakai namun tidak muncul di log/backup/config TOML.
3. Test Responses sukses/gagal/offline; Ready saat idle berarti aplikasi siap menerima tindakan, sedangkan keberhasilan katalog dan Responses dilaporkan terpisah di Provider.
4. Task menambah, mengubah dan menghapus file; cek preview, approval, Stop dan snapshot. Ubah file setelah task: restore wajib menolak konflik.
5. Background/rotate/kill aplikasi selama streaming; riwayat parsial bertahan, tidak ada retry otomatis atau dua task paralel.
6. Uji sandbox dengan command sederhana sebelum proyek nyata. Jika kernel menolak, tampilkan kegagalan; jangan menambahkan fallback tanpa sandbox secara diam-diam.
7. Uji Stop saat pemasangan/launch/import/snapshot/turn-start, lalu ganti chat; tidak ada proses atau turn lama yang melanjutkan task baru. Ulangi task setelah bridge lama idle dan periksa wake lock aktif/idle pada perangkat.
8. Isi batas riwayat/snapshot, hapus chat melalui konfirmasi, lalu bersihkan snapshot tak terpakai. Chat lain, snapshot yang masih dirujuk, `.git`, symlink target, dan file proyek harus tetap utuh. Sesi rusak harus membatalkan cleanup, bukan menghilangkan referensinya.
9. Ubah judul chat, sematkan, arsipkan, tutup dan buka ulang APK. Sematan dan arsip bertahan; perubahan judul/sematan tidak mempromosikan waktu aktivitas. Pulihkan arsip, cari judul melalui runtime, lalu buka hasil pada proyek yang benar. Aksi native tanpa dukungan runtime mengembalikan error merah dengan debug metode/kode; idle, identitas turn, konfirmasi dan pemulihan tetap menjadi prasyarat.
10. Salin prompt, jawaban, blok kode, dan detail tool yang dibuka. Clipboard harus sesuai teks yang ditampilkan, tanpa key provider atau output tersembunyi. Teks kosong atau di atas 128 KiB UTF-8 tidak boleh disalin; uji teks Unicode dekat batas tersebut.
11. Edit prompt pada chat dengan beberapa turn selesai. Batal edit/konfirmasi tidak mengubah riwayat. Setelah konfirmasi revert, turn terpilih dan semua sesudahnya hilang, prompt revisi menjadi turn baru pada thread yang sama, dan file workspace tetap pada kondisi saat ini. Pesan lama tanpa ID native tidak dapat diedit.
12. Putuskan koneksi atau matikan proses saat revert dan saat resend sudah diterima tetapi respons `turn/start` belum diterima. Setelah restart pengiriman harus diblokir sampai pemulihan native. Prefix dan draft edit dipertahankan; turn resend hanya dipulihkan setelah ID, prompt, dan status terminal terverifikasi. Pemulihan tidak mengulang revert atau mengirim prompt otomatis. Ulangi dengan kegagalan penyimpanan lokal, termasuk penulisan completion.
13. Dengan proyek A aktif, rename/arsipkan/hapus chat proyek B lalu kirim di A; tool dan snapshot harus tetap memakai A. Buka hasil pencarian yang dibuat sebelum turn berikutnya atau reset provider: transcript terbaru harus tetap utuh dan asosiasi thread lama tidak boleh kembali.

## Native coding chat

Implementasi mengikuti kontrak app-server Codex `rust-v0.174.0`: `model/list`, `collaborationMode/list`, `turn/start`, `item/tool/requestUserInput`, serta notifikasi item/tool. Capability discovery membatasi pilihan model/effort/mode; metadata Codex bukan bukti kompatibilitas live provider kustom. Plan memakai `plan`, label Build memakai `default`, dan instruksi mode builtin dipilih melalui `developer_instructions: null`.

Generic `@file` dan dispatcher slash CLI tidak diemulasi. Aksi Compact memanggil RPC native; slash lain ditolak. Tool cards dibatasi 100 item, output 16.000 karakter per item dan tidak disimpan ke transcript. Pengujian perangkat, UI interaktif, dan provider live belum dilakukan; unduhan runtime/dependency di atas 10 MB tidak dilakukan.
