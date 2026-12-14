# Validation record

## Setup otomatis dan tab Plan/Build — 14 Desember 2026

| Cakupan | Pemeriksaan |
| --- | --- |
| Progres runtime | Fixture installer mencakup dua arsip cache diikuti satu transfer. Progres dihitung dari total byte manifest. Tes engine menahan inspeksi akhir untuk memastikan status siap baru muncul setelah pemeriksaan selesai. |
| Pemulihan setup | Tes engine mencakup percobaan ganda, pemulihan akses, kegagalan membaca pengaturan, penggantian API key yang tidak terbaca, pembatalan, dan redaksi pesan installer. Skenario instrumentation mencakup tarikan pendek, gestur dibatalkan, dan pelepasan setelah melewati ambang coba ulang. |
| Setup dan chat | Tes JVM mencakup presentasi setiap tahap pemasangan, anggaran tinggi composer saat ruang berkurang, kontras tautan pada kedua tema, serta pemisahan konfigurasi MCP tersimpan dan perubahan formulir. Fixture engine memeriksa uji koneksi dan login MCP pada konfigurasi tersimpan ketika sesi chat sudah memiliki thread. |
| Gate lokal | 130 tes Python dengan satu skip, 284 tes core, dan 76 tes JVM per flavor. Kedua APK aplikasi dan kedua APK instrumentation ARM64 dirakit. Kedua APK aplikasi lulus `tools/verify_apk.py` untuk build #1. |
| APK Minimal ARM64 debug | SHA-256 `92870f35c47bfc74e67150fc936bff1c4c8204deae35f23dfb0dc48b7241142f`. |
| APK Standalone ARM64 debug | SHA-256 `00e66b71b25499913506100e049a2d61b4300f6c5a3ec82c1c20d77cc774d9d9`. |
| Penerimaan perangkat | Belum diuji. Pemasangan pertama, gesture coba lagi, fokus saat progres berubah, keyboard, rotasi, TalkBack, ukuran target sentuh, dan tampilan WebView perlu diamati pada perangkat. |
| Eksekusi x86_64 dan layanan nyata | Belum diuji untuk revisi ini. |

## Verifikasi Task 6 — runtime, Node, dan browser — 13 Desember 2026

Task 6 menggabungkan verifikasi source, fixture guest, runtime ARM64, APK kedua flavor, dan batas bukti eksternal. Bukti fixture, Termux, assembly, UID APK, dan layanan nyata dipisahkan agar hasil host tidak dibaca sebagai acceptance perangkat atau provider.

| Metode / cakupan | Status | Bukti dan batas |
| --- | --- | --- |
| Fixture/tooling | lulus | Gate akhir `task-6-tests.log`: 130 tes Python, satu skip karena keterbatasan hardlink host. Adapter research/browser menjawab MCP `initialize` dan `tools/list` di guest offline; fixture Node/npm/npx dan pemeriksaan payload tersedia pada `task6-build.log`. |
| Capability probe Codex 0.174.0 (Termux UID, provider fixture) | lulus | Probe baru pada `task6-capability/report/capabilities.json` dibandingkan dengan baseline Task 1 `probe/capabilities.json`: discovery plugin/app tetap kosong, satu MCP fixture terdaftar, tool MCP dan Responses turn baru/resume selesai. Pada `thread/start` dan `thread/resume`, event web tetap `NotExposed`; keduanya mengirim 13 tool yang sama kepada fixture. Ini proses app-server Termux dengan fixture sintetis, bukan cold-start APK atau provider nyata. |
| Build reproducible ARM64 dan kontrak flavor | lulus | `task6-build.log`: `tools/prepare_runtime.py --abi arm64-v8a --verify-reproducible`; rootfs dibangun dua kali dan verifikasi berakhir `READY`. `tools/validate_runtime.py` untuk `standalone` dan `minimal` ARM64 lulus pada `task-6-tests.log`. |
| Core dan app JVM | lulus | `task-6-tests.log`: 276 tes core, serta 71 tes unit pada masing-masing flavor Minimal dan Standalone, tanpa failure/error/skip. AndroidTest kedua flavor berhasil dikompilasi dan APK instrumentation dirakit; tes instrumentation belum dieksekusi. |
| APK Minimal ARM64 debug | lulus | `app/build/outputs/apk/minimal/debug/app-minimal-arm64-v8a-debug.apk`, build #1; `tools/verify_apk.py` lulus. Ukuran 29.126.020 byte; SHA-256 `8668e3c8131674ccdee66b383daea5f9bc5bc306ba160a8b219e4ee1bf21e2ce`. |
| APK Standalone ARM64 debug | lulus | `app/build/outputs/apk/standalone/debug/app-standalone-arm64-v8a-debug.apk`, build #1; `tools/verify_apk.py` lulus. Ukuran 359.704.448 byte; SHA-256 `768f15e1f2173a3b6f80b576337513a83a7abf529ca19d6a4440c4ce2ea7a31f`. Manifest runtime dan seluruh tujuh native library cocok byte demi byte dengan APK Minimal. |
| APK AndroidTest Minimal / Standalone | lulus | Keduanya berhasil dirakit, masing-masing 2.568.334 / 2.713.946 byte. SHA-256: Minimal `392167b74c463cc944ad2b0a633f010dd89a1b612758c40b22cacb81aa72ac4c`; Standalone `eb1dbe0f9e61706827df666fe88e4890787edc46ec8863d574bb13a9ed0365d2`. Assembly tidak berarti instrumentation telah dijalankan. |
| Fixture setup/cache/repair Standalone dan Minimal | lulus | Suite JVM menguji pemasangan dari asset Standalone, sumber download Minimal dengan cache terverifikasi, setup offline berbasis fixture, dan repair. Tes terarah juga mengekstrak tiga arsip ARM64 aktual dari bundle Standalone dengan pemeriksaan link dan batas expanded-size. Ini bukan cold download atau instalasi resource penuh dari UID APK. |
| UID APK/perangkat | belum terverifikasi | Tidak tersedia executable `adb` maupun perangkat. Tidak ada instalasi APK, tes instrumentation, cold setup, screenshot perangkat, atau verifikasi Keystore/lifecycle pada UID APK. |
| Provider dan website publik | belum terverifikasi | Tidak ada key/account Brave atau provider eksternal yang digunakan dan tidak ada website publik yang dipilih untuk acceptance. Adapter lokal tidak membuktikan pencarian provider live maupun kutipan halaman eksternal. |
| Marketplace dan MCP eksternal | belum terverifikasi | Dalam probe fixture, katalog plugin/aplikasi kosong dan satu MCP sintetis terdaftar. Login, panggilan tool eksternal dan persistensi setelah restart APK memerlukan layanan yang dapat diakses. |
| Unduhan awal Minimal | belum terverifikasi | Resource bundle baru belum dipublikasikan dalam pengujian ini. Cache dan repair diuji dengan fixture. |
| Gambar screenshot diterima model | belum terverifikasi | Tes WebView untuk DOM dan screenshot baru dirakit. Tampilan pada perangkat dan penerimaan gambar oleh model belum diamati. |
| x86_64 runtime execution | tidak tersedia | Tidak ada QEMU x86_64 yang cocok dengan executor terpin. Kontrak ABI/validator dan lockfile tercakup oleh tooling; runtime Node/MCP x86_64 tidak dijalankan. |

Bundle ARM64 identik antar-flavor dengan ID `596c450af36102024aff07c94fd64de4acfa257a5322d39ac1b2fb85da773cca`. SHA-256 rootfs `cf5347aa9d438bdf353c4672dd7f1bfd37ee2fd5c95729c92084b51c4ffad6d6`. Manifest mencatat tiga resource berukuran compressed 261.705.647 byte dan expanded 713.242.250 byte. Preflight saat cache kosong meminta 1.079.805.497 byte (resource compressed + seluruh expanded + cadangan 100 MiB), di samping runtime lama/proyek/data yang sudah ada; README membulatkan kebutuhan menjadi sekurangnya 1,1 GiB. APK Standalone memuat ketiga arsip untuk setup tanpa jaringan; Minimal mengambil bundle melalui HTTPS. Uji byte penuh kedua jalur dari UID APK tetap belum tersedia.

Build lokal memverifikasi APK output metadata build #1 dengan SDK platform 36 dan AAPT2 yang ditentukan lewat `AAPT2`. Perintah gabungan dan verifier mengembalikan sukses; log, manifest, dan APK berada di worktree lokal dan tidak dipublikasikan. Fixture Vite ARM64 dengan Node `v24.24.0` dan npm/npx `11.21.3` sebelumnya menjalankan `npm ci --offline`, `npm run build`, server `dev/` loopback, HTTP 200, lalu penghentian proses; rinciannya ada pada `.superpowers/sdd/runtime-integrations-web-frontend/node/vite-task4/evidence.md`. Website HTTPS publik, HMR/WebSocket, dan penerimaan screenshot oleh model tetap belum terverifikasi.

## Connection status, agent outline, dan motion — 13 Desember 2026

Command nonzero biasa tetap tercatat di terminal/detail dan diagnostics tanpa membuat error global. Bukti runtime/sandbox spesifik masih dapat menghasilkan notice. Dot header memakai kegagalan server yang eksplisit, bukan generic error; teks visual dihapus. Outline selected tab dan composer mengikuti Plan/Build, dengan transisi warna, pulse streaming, drawer, halaman, dan ringkasan yang dibatasi lifecycle/animation scale.

Verifikasi setelah review: 245 tes core lulus, tanpa failure/error/skip (`.superpowers/sdd/connection-status-agent-motion/review-green.log`, BUILD SUCCESSFUL 1m31s); delapan tes Python probe lulus (`python-final.log`). Android sesudah perbaikan lulus (`android-after-review.log`, BUILD SUCCESSFUL 8m32s, 122 task): Minimal dan Standalone masing-masing 64 unit tests tanpa failure/error/skip; kedua APK instrumentation ARM64 berhasil dirakit. Regresi explicit connect dengan bridge yang masih tersambung diamati gagal sebelum perbaikan dan lulus pada suite akhir. Drawer mempertahankan konten visual selama exit dan memblokir input/fokus; regresi Compose ditambahkan tetapi belum dijalankan pada perangkat.

Acceptance perangkat belum tersedia: pulse/warna/disposal, ukuran sentuh lengkap, drawer/fokus/Back, animation scale berubah saat resumed, lifecycle, composer theme/font/IME, Stop dan pemeliharaan draft/scroll belum dibuktikan oleh assemble. Custom gate animation scale belum mengamati perubahan setting secara langsung saat resumed. Cakupan integrasi tambahan untuk failed-turn, storage, disconnect dan stale-client masih diperlukan. Pekerjaan root/runtime dan UI sebelumnya dipertahankan; tidak ada install, salinan distribusi, perubahan versi/policy/payload, merge atau push untuk plan ini.

Log `/sdcard/20261213-092240-645-bd9c527a.log.txt` mencatat exit 1 command dan 31 webSearch `NotExposed`; penyebab web native belum terverifikasi. Doctor 20 OK/TERM=dumb dan HTTPS shell berhasil merupakan laporan pengguna, bukan bukti web native berhasil.

## Chat UI terminal layout — 13 Desember 2026

Status jawaban aktif, terminal command/output, salin jawaban selesai, serta tab Plan/Build dan selector model/effort telah diimplementasikan. Verifikasi akhir setelah perbaikan review: 228 tes core lulus (`review-green-core.log`, 1m11s), 63 tes aplikasi per flavor lulus, dan kedua APK instrumentation ARM64 Minimal/Standalone berhasil dirakit (`final-after-review.log`, 3m21s). Tidak ada failure/error/skip pada suite unit tersebut. Dua regresi review telah melalui RED→GREEN: pengurutan aktivitas terbaru dan eligibility salin setelah final commit gagal.

Instrumentation belum dijalankan: target adb tidak tersedia. Acceptance 360/390/412dp, font scale 1.5×, IME, tema, manual scroll, clipboard dan paging terminal tetap pending. Tidak ada APK distribusi baru atau perubahan versi untuk pekerjaan UI ini.

## Akses penuh Codex dan root opsional — build ARM64 11, 12 Desember 2026

Verifikasi gabungan terbaru lulus: `final-shared-grace-suite.log`, BUILD SUCCESSFUL dalam 4m52s, 124 task: 221 tes core dan 63 tes aplikasi per flavor, serta perakitan kedua APK instrumentation. Tiga temuan review memiliki regresi yang lulus, termasuk kegagalan signal pada STOP/recovery. Suite Python: 99 tes, satu hardlink dilewati karena pembatasan host. Actionlint lulus tanpa shellcheck. Instrumentation belum dijalankan pada perangkat.

Sesuai permintaan pengguna, distribusi lokal dibatasi ARM64. Empat APK build 11 (standalone/minimal × debug/release) dibangun dan disalin ke `/sdcard/CodingSachet-local-build-11-arm64/`. Keempatnya lulus verifier payload dan signature; manifest/native identik antar-flavor/build type, release non-debuggable, dan hash salinan cocok sumber. `SHA256SUMS` serta `validation.json` tersedia di direktori tersebut. Sertifikat SHA-256: `72a22f6cfd259cf673e2e7a3ec9b9b71a763b77755fee44028d01174a7dd7bf2`. Signing memakai development key lokal, termasuk release; kompatibilitas upgrade APK lama belum dibuktikan. Build x86 dihentikan sesuai perubahan lingkup.

Acceptance root dari UID APK dan UI perangkat tetap pending. Hasil host/Termux/QEMU tidak menggantikannya. Catatan berikut menyimpan riwayat run sebelumnya; status build/delivery terkini adalah paragraf di atas.

### Riwayat implementasi dan kegagalan yang diperbaiki

Run terarah terbaru: SYNC dan regresi review lulus; 30 tes dijalankan dengan satu kegagalan pada deadline recovery historis empat detik. Tes recovery kini menghitung satu masa tunggu bersama untuk lima child dan tetap memeriksa semua child berhenti, dengan deadline produksi 30 detik. Suite gabungan berikutnya masih berjalan. Catatan run di bawah bersifat historis.

Review terbaru menemukan tiga masalah yang sedang diperbaiki: retry root saat startup belum memuat pengaturan, transaksi kontrol FIFO yang bersamaan, dan cleanup yang belum memeriksa survivor sesudah signal. Build ARM draft nomor 11 gagal pada compiler instrumentation ketika job Gradle lain memperbarui `core.jar`; artefak draft tidak dibagikan. Build akhir dijalankan berurutan setelah regresi review lulus. Signing lokal menggunakan development key yang tersedia, sehingga kompatibilitas upgrade dengan key APK lama belum dibuktikan.

Regresi retry startup lulus setelah perbaikan. Tes pertukaran kontrol bersamaan lulus; regresi kegagalan signal mereproduksi false success pada STOP dan recovery, lalu ditambahkan pemeriksaan survivor sebelum metadata diperbaiki. Suite gabungan setelah perbaikan gagal pada timeout SYNC fixture 10 detik. Deadline tes disamakan dengan batas produksi 30 detik dan diberi diagnostik; run terarah masih berjalan, sehingga suite akhir belum dinyatakan lulus. Verifikasi tooling terbaru: 99 tes Python, satu hardlink dilewati oleh pembatasan host; actionlint lulus tanpa shellcheck.

Pembaruan host: `stop-survivor-green-suite.log` lulus core dan kedua flavor serta merakit kedua APK instrumentation (124 task). `quiesced-sync-green.log` lulus tes supervisor dengan FIFO nyata untuk STOP lambat, aplikasi mati, dan penjedaan writer saat perbaikan metadata. Semua berjalan dengan UID host, bukan grant `su` APK. Suite Python terbaru: 99 tes lulus, satu hardlink dilewati. Actionlint 1.7.12 lulus dengan shellcheck dinonaktifkan karena tidak tersedia. Integrasi direktori home/tmp/scratch terkelola masih menunggu suite berikutnya; angka dan status di bawah merupakan catatan run sebelumnya.

- Konfigurasi, thread/start, thread/resume, dan turn/start memakai `never` serta `danger-full-access`. Adapter persetujuan memvalidasi kontrak tool; permintaan input pengguna tetap interaktif.
- Suite core dan unit test kedua flavor lulus setelah integrasi helper native (`native-integration-suite.log`, BUILD SUCCESSFUL, 56 task). Suite Python terakhir sebelum integrasi gate CI: 95 tes lulus, satu tes hardlink dilewati karena pembatasan filesystem/SELinux host. Helper ownership dibangun untuk ARM64 dan x86_64; eksekusi x86_64 pada Android belum dibuktikan.
- Probe `execution_policy_probe.py` terhadap Codex 0.174.0 ARM64 nyata berhasil mencari file, menulis marker, dan menjalankan shell tanpa request persetujuan pada thread baru dan thread lama yang di-resume dengan override kebijakan. Fixture Responses berjalan lokal tanpa key pengguna. Hash Codex/Code Mode host sebelum dan sesudah identik. Bukti lokal: `.runtime/execution-policy/result.json` dan `events.json`.
- Gate yang sama lulus untuk x86_64 melalui QEMU dengan executor terpin; kedua turn memverifikasi exit code shell 0 dan marker pencarian/output. Suite Python terbaru: 98 tes, satu hardlink dilewati oleh kebijakan host. Ini bukti host/emulasi, bukan acceptance APK pada perangkat.
- Tes FIFO Android dengan UID Termux mereproduksi token yang rusak oleh escape raw-string, lalu race cleanup yang membunuh helper ownership. Escape diperbaiki dan STOP diberi pemilik cleanup tunggal. Regresi tambahan memeriksa tidak ada proses bertoken tertinggal; suite setelah perbaikan masih berjalan. Suite gabungan sebelumnya gagal pada deadline recovery empat detik saat probe QEMU berjalan bersamaan; tes recovery terarah kemudian lulus. Jangan menganggap suite akhir sudah hijau.
- Instrumentation `RootRuntimeDeviceTest` menyiapkan pemeriksaan grant su dari UID APK dan pemulihan file root-owned `0600` menggunakan helper yang dibundel. Tes ini belum dijalankan, serta tidak menggantikan acceptance app-server/root-tool dan lifecycle.
- Traversal ownership memakai helper aplikasi berbasis descriptor, menolak symlink pada komponen root, mount lain, dan hardlink file. Regresi lokal menguji symlink yang berubah bersamaan dan mempertahankan isi/mode. Ini pengujian UID Termux, bukan pembuktian perubahan ownership root pada UID APK.
- Root memerlukan grant `su` untuk UID APK serta verifikasi UID host. Penghentian seluruh turunan, quiesce sebelum sinkronisasi, recovery timeout, dan acceptance perangkat masih terbuka; Tasks 4–7 belum lengkap. Tidak ada APK terbaru yang dibangun atau disalin untuk perubahan ini. Folder `/sdcard/CodingSachet-local-build-10/` berisi build sebelumnya.

Acceptance wajib: grant/deny/revoke `su` dari APK, UID aplikasi tanpa root, root baru/resume, STOP dan process death dengan turunan aktif, kegagalan ownership, pemulihan journal sebelum runtime siap, serta pemeriksaan tidak ada proses/file root yang tertinggal. Build/JVM/Termux tidak menggantikan bukti ini.

## Standalone/minimal — pekerjaan distribusi aktif

- Task 1–3 diterima: configured rootfs kedua ABI memiliki dua build identik, tool/payload smoke lulus, manifest v2 dan store verified cache tersedia. ARM64 rootfs SHA-256 `8a2c3d4a1ca5a0cfde509aca87fbb551805da069b69e68ee2f4dfbadca001cac`; x86_64 `8dba907d61be2dcc38841fdf8ee89f63978cd6e67d3940657217b5511965f1aa`.
- Task 4–7 diimplementasikan; acceptance perangkat masih terbuka. Verifikasi terakhir Task 7: 190 tes core, 20 tes aplikasi per flavor, dan 79 tes tooling Python lulus. APK instrumentation memuat tes instalasi/staged probe, approval, Thinking, dan incremental rendering, tetapi belum dieksekusi: SDK lokal tidak menyediakan ADB. Tidak ada klaim bahwa UI/device atau bug buffering pengguna telah diterima.
- Setelah review independen, empat temuan Important diperbaiki: rollback berulang mempertahankan root/stamp dengan journal recovery, tes executor memakai fixture portabel, pilihan halaman kode disimpan pada lingkup pesan, dan ringkasan meredaksi kredensial yang terbelah antar-delta. Suite akhir lulus 192 tes core, 21 tes aplikasi per flavor, 83 tes Python; ekstraksi enam archive nyata dijalankan pada kedua flavor. APK instrumentation terbaru berhasil dikompilasi, termasuk regresi halaman tengah kode >32K, tetapi belum dieksekusi pada perangkat. Actionlint lulus dengan label runner khusus yang dideklarasikan.
- Probe Codex 0.174.0/PRoot nyata mengamati tiga delta berbeda sebelum fixture diizinkan mengirim delta berikutnya/final. StateFlow diuji sebelum completion dengan persistence tertahan. Bukti ini membedakan transport/state dari frame Compose yang masih memerlukan perangkat.
- Task 8 menambahkan gate anonymous HTTPS dengan fixture TLS nyata: 404, checksum salah, oversized, dan redirect downgrade ditolak; existing asset yang berbeda ditolak sebelum upload. URL resource aktual diperiksa anonim dan mengembalikan HTTP 404. Publikasi resource/APK belum dijalankan.
- Matriks workflow menargetkan delapan APK, input bersama sekali per ABI, signature release cocok keystore, non-debuggable, dan mapping per flavor/ABI. Executor saat ini dipin ke Termux ARM64; runner Actions khusus masih harus diprovisikan dan diverifikasi, termasuk kompatibilitas runner/action Node. Workflow belum terbukti berjalan end-to-end. Build lokal dengan key sementara membuktikan packaging/signature, bukan signing distribusi.
- Matriks lokal final selesai exit 0 (`.runtime/task9-final-matrix.log`): delapan APK arm64-v8a/x86_64 × standalone/minimal × debug/release lolos verifier. Manifest/native identik antar-flavor pada masing-masing ABI/build type; seluruh release non-debuggable, sertifikat cocok key uji sementara, mapping tersedia per flavor/ABI. Artefak ada di `.runtime/task8-dist/`. Ukuran release standalone/minimal: ARM64 216.233.185/3.218.613 byte; x86_64 215.663.595/3.224.339 byte. Ini bukan APK dengan signing distribusi.

Gate akhir tetap memerlukan instalasi Android dalam UID aplikasi, seluruh tes Compose, setup standalone tanpa jaringan, minimal cold download/retry/cancellation/cache/repair, perpindahan flavor, provider dan sandbox yang sebenarnya, anonymous public resource sukses, serta matriks CI dengan signing distribusi. Matriks delapan APK lokal dengan key uji sudah lulus. Review independen seluruh branch selesai dengan perbaikan empat temuan Important dan suite hijau; acceptance perangkat/publication tetap terbuka. Merge/push belum dilakukan.

## Riwayat panjang, compaction native dan format jawaban — 9 Desember 2026

- Verifikasi akhir setelah perbaikan review: **151 tes core dan 4 tes ProviderApi lulus**, tanpa failure/error/skip. `:core:test :app:testDebugUnitTest :app:compileDebugKotlin :app:assembleRelease --offline` berhasil dalam 5 menit 5 detik (80 task, 15 dieksekusi), termasuk R8/resource shrinking. APK fixture unsigned berukuran 2.980.795 byte, mapping R8 31.351.754 byte. Fixture tidak berisi assets runtime distribusi; hasil ini membuktikan build, bukan instalasi atau acceptance perangkat. Lisensi CommonMark/autolink pada APK identik dengan sumber.
- **14 tes tooling Python lulus** setelah perbaikan review dalam 8,670 detik. Regresi core memakai SQLite nyata melalui driver eksternal Python: transcript melampaui 8 MiB, halaman 50 pesan/4 MiB, ID pesan stabil, metadata-only history, revisi basi, rollback penulisan/migrasi, batas record/sesi, serta edit dan recovery di luar halaman terbaru. JSON lama tetap disimpan; truncation dan penanda native commit dalam transaksi yang sama.
- `tools/compaction_probe.py` lulus kembali setelah perbaikan review terhadap Codex **0.174.0 aarch64 nyata di PRoot**, memakai workspace/CODEX_HOME baru dan fixture Responses lokal. Batas auto-compact 1.024 token hanya di konfigurasi fixture; konfigurasi APK tetap mengikuti native. Trace membuktikan turn pengguna pertama, turn compact manual, lalu turn pengguna dengan compact otomatis; semuanya selesai pada thread yang sama dan marker workspace tetap utuh. Empat request fixture `/responses` diterima. Bukti: `.runtime/compaction-probe/c3c5969324894b9db78b93ed64bc7a52/result.json` dan `events.json`.
- `tools/chat_management_probe.py --model-optional` juga lulus kembali: default model native `gpt-6.2-sol`, revert/resend pada thread yang sama, prompt terhapus tidak masuk konteks pengganti, recovery setelah restart, lifecycle dan workspace utuh, dengan tiga request Responses. Bukti: `.runtime/long-chat-history-probe/13ced882ac3a403898334a114bec17af/result.json`.
- Regresi compaction membedakan acknowledgement dari terminal event, mempertahankan ownership dan marker setelah putus/restart, menolak event asing/basi, dan tidak mengulang prompt/RPC saat rekonsiliasi. Last-request dan cumulative token usage ditampilkan terpisah; angka itu tidak dianggap persentase okupansi konteks. Riwayat lokal tetap ada setelah compact.
- Burst 120 tool tersimpan per thread/turn/item dan tetap tersedia setelah reload, melampaui cache live 100 item. Ringkasan memakai seluruh turn, detail dipaging 50 item, output terpotong diberi penanda, dan API key yang terbelah antardelta tidak diserialisasi. Approval dan pertanyaan tetap terpisah dari kelompok tool yang dilipat.
- Parser CommonMark/GFM **0.24.0** dan autolink **0.11.0** terpin; lisensi dibundel pada assets. Fixture menguji tabel, quote, nested list/task, emphasis/strike, tautan http/https, HTML/gambar inert, streaming terpotong, batas struktur dan pasangan Unicode. Parsing di luar dispatcher UI, fallback plain text mempertahankan seluruh isi, dan copy memakai teks bagian yang ditampilkan. Tidak ada WebView atau pengambilan gambar remote otomatis.
- Satu review independen menemukan tiga masalah Important yang direproduksi RED sebelum perbaikan: record besar melewati CursorWindow Android, recovery resend menghapus tool milik turn pengganti yang dipertahankan, dan nested Markdown melewati anggaran tampilan. Pembacaan pesan kini memakai potongan 100.000 Unicode code point, metadata/detail tool dibaca per record, dan regresi membatasi setiap hasil query SQLite ke 1 MiB. Recovery hanya mempertahankan aktivitas thread/turn pengganti yang sudah diverifikasi native. Anggaran halaman rich Markdown menghitung turunan; container yang terlalu besar menjadi plain text lengkap yang dipaging.
- Satu temuan Minor ditunda: setelah chat aktif dihapus, hitungan tool untuk chat pengganti belum diperbarui sampai chat tersebut dipilih lagi. Data aktivitas tersimpan tetap ada.

Acceptance perangkat untuk perubahan ini masih diperlukan:

1. Upgrade APK dengan JSON lama termasuk interrupted/pending operation; verifikasi migrasi SQLite, reopen, kill/restart di UID aplikasi, rollback storage penuh, dan akses pesan lama tanpa kehilangan marker atau file sumber. Uji record besar pada driver Android/CursorWindow, bukan hanya SQLite JVM.
2. Buka transcript panjang, pindah halaman, ketik draft, kirim lalu edit pesan lama. Pesan yang belum terlihat tetap ada; revert hanya menghapus target dan sesudahnya dalam thread yang sama. Uji putus saat compact/revert/resend dan pastikan recovery tidak mengirim ulang otomatis atau mengembalikan workspace.
3. Dengan provider produksi, amati compact otomatis native dan kegagalannya; idle baru tersedia setelah terminal yang terverifikasi. Pastikan last/cumulative usage dan model window yang tidak diketahui tidak berubah menjadi persentase konteks rekaan.
4. Pada 360/390/412 dp, tablet, font besar, IME dan TalkBack: periksa heading/list/task, tabel/kode yang dapat digeser, navigasi bagian, tautan yang hanya terbuka saat ditekan, copy sesuai bagian, dan respons panjang yang tetap dapat dibaca.
5. Uji banyak tool, kegagalan campuran, detail terpotong, paging/reload dan clipboard sistem. Approval/pertanyaan harus tetap terlihat dan dapat dijawab saat kelompok tool dilipat.

Build, tes SQLite eksternal dan probe lokal tidak membuktikan render/IME/TalkBack, driver SQLite Android, process death UID APK atau kompatibilitas compaction provider produksi. Batas kernel sandbox PRoot tetap berlaku. Review independen selesai; seluruh temuan Important telah diperbaiki dan suite/build/probe akhir lulus. Belum ada instalasi, merge, push atau publikasi untuk tugas ini.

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
# Command failure diagnosis (2026-12-13)

Device log `20261213-053131-469-b150d40a.log.txt` shows the optional bubblewrap probe denied access to overflowuid, but contains no command protocol output to establish the cause of a failed tool. The prior UI labeled every failed/declined item as a sandbox/runtime fault. The current fix reports evidence-based categories and exit codes, points to existing terminal details, and exports only allowlisted failure metadata (no command, output or native IDs).

The credential-free execution-policy probe passed on this Termux app UID for new threads and legacy resumed threads, with no interactive approvals and unchanged Codex/helper hashes. This does not establish success on the APK UID. Final verification: 232 core tests and 63 application unit tests per flavor passed with zero failures/errors/skips; Minimal and Standalone ARM64 debug APKs assembled successfully in 3m30s. Logs are in `.superpowers/sdd/2026-12-13-command-failure/` (`green-core.log`, `android-green.log`). No privilege or execution-policy changes were made for this fix. These APKs have not been copied to /sdcard or exercised under the APK UID.

Fresh scoped review found no Critical/Important findings. Deferred minors: exit 127 alone uses the conventional missing-executable diagnosis, which can overstate an explicit return 127; the inferred-failure regression has a narrow publication race in its wait condition. The supplied device log still does not establish the actual command failure cause.
# Tool-result evidence investigation (2026-12-13)

The supplied app-only log confirms the duplicate-path apply_patch invocation error and a completed turn; it excludes protocol bodies and cannot establish why web.run appeared empty. The original audit report has not been exported from the APK workspace.

The new loopback tool-result probe verifies actual Codex/PRoot command stdout and exit status against the next Responses request's matching function_call_output. Text, empty stdout, and exit 7 controls passed under the Termux UID, with unchanged executable hashes. This establishes command transport only; APK UID and web capability results remain unverified. Schema generated from the same executable confirms webSearch.results, MCP structuredContent, and dynamic contentItems notification fields.

Projection and bounded diagnostic metadata passed 241 core tests with zero failures/errors/skips (`review-green-core.log`, BUILD SUCCESSFUL 1m15s). Eight Python probe tests passed. The review's escaped-JSON credential leak was reproduced by a failing regression, then fixed before truncation. Shared terminal/detail placeholders distinguish pending, explicit empty, nontext, omitted native result and legacy unknown output.

Final Android verification passed: Minimal and Standalone each ran 63 unit tests with zero failures/errors/skips, and both ARM64 instrumentation APKs assembled (`android-after-review.log`, BUILD SUCCESSFUL 3m37s). The first run timed out in `RootSessionSupervisorTest.stopAcknowledgementSurvivesMainChildExitDuringSlowOwnershipSync` at its 10-second STOP-response deadline (`android-final.log`); both its unchanged focused rerun and the full rerun passed. No root production change was made. Instrumentation execution remains unavailable without adb. Deferred review minors: duplicate events at the exact diagnostic cap may produce a conservative limit marker; MCP/detail/clipboard parity and additional lifecycle integration acceptance coverage are incomplete. No raw protocol logging, policy/privilege change, APK installation or distribution is part of this plan.
