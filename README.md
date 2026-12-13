# Coding Sachet

Standalone coding assistant Android: Kotlin + Compose Foundation, PRoot Ubuntu per ABI, dan Codex CLI app-server melalui JSON RPC stdio. Provider bawaan di formulir adalah `https://api.xingchiapi.com`; engine adalah Codex, bukan OpenCode. Repositori ini terpisah dari proyek lama `coding-sachet`.

**Status:** fitur native Codex, opsi root, integrasi MCP, riset sumber, runtime Node.js, dan preview browser tersedia di source. Build dan bukti lokal dicatat di `docs/VALIDATION.md`; penggunaan provider live, eksekusi pada UID APK, dan penerimaan perangkat tetap perlu dibuktikan terpisah.

## Fitur A–E

- Runtime terpin dan diverifikasi SHA256; pemasangan staging, pemeriksaan ABI dan ruang kosong.
- UI Compose dengan token visual Z.ai gelap/terang, header ringkas, composer 24 dp, drawer proyek/riwayat, Files/Changes melalui menu, serta tool inline yang dapat dilipat. Pesan pengguna berupa bubble, jawaban assistant memakai prose dan blok kode yang dapat disalin. Preview proyek memakai WebView terbatas; kemiripan piksel dan penerimaan perangkat belum diverifikasi melalui screenshot pada perangkat.
- Startup Base URL + API key tersembunyi; Android Keystore AES-GCM, DataStore, model katalog atau manual, pengaturan dapat diubah. URL tidak otomatis ditambah `/v1`.
- Handshake, thread baru/resume, streaming delta, persetujuan tool otomatis untuk kontrak yang didukung, Stop, reconnect manual. Permintaan input pengguna tetap interaktif. Hanya satu task aktif; tidak mengulang request otomatis.
- Proyek privat, impor ZIP ke proyek kosong, viewer, perbandingan isi file, snapshot sebelum task, restore yang menolak konflik setelah task. Stop tidak melakukan undo.
- Foreground service, wake lock terbatas, riwayat atomik, teks parsial dipertahankan, penanda task terputus, batas storage/output/riwayat, dan deteksi offline.

Dot hijau membutuhkan bridge siap dan bukti streaming Responses; berkedip selama streaming. Merah menandakan koneksi gagal, abu-abu belum diketahui/connecting. Katalog model HTTP 200 tidak memverifikasi kompatibilitas Responses.

## Prasyarat dan batas MVP

Android 10+ ARM64 (`arm64-v8a`) atau Intel/AMD 64-bit (`x86_64`), sideload, tanpa root. Runtime berisi Ubuntu base, Codex 0.174.0, Node.js, npm, npx, Git, curl, sertifikat CA, Python, ripgrep, patch dan bubblewrap. Binary Codex terpin hanya mendukung dua ABI 64-bit tersebut. Eksekusi bundle terbaru di x86_64 belum diuji. Sediakan sekurangnya 1,1 GiB ruang kosong untuk setup ARM64 saat cache runtime kosong, di luar proyek dan data aplikasi yang sudah ada.

`targetSdk=28` disengaja untuk eksperimen sideload yang mengeksekusi guest binary di direktori privat; `minSdk=29` dan compile SDK 36. Ini menghasilkan peringatan Gradle dan bukan konfigurasi distribusi Play Store. Jangan menaikkan target tanpa mengganti serta menguji strategi eksekusi runtime. Kompatibilitas instalasi dan kebijakan OEM tetap harus diuji lewat APK tahap F.

PRoot bukan batas keamanan. Konfigurasi, thread baru/resume, dan setiap turn memakai `danger-full-access` serta approval `never`; ini memberi Codex akses sesuai UID proses Android. Root hanya dipilih setelah `su` memberi grant kepada UID APK dan launcher memverifikasi UID nyata/efektif 0. Tanpa grant yang terverifikasi, runtime menggunakan UID aplikasi. Dukungan root masih memerlukan pengujian perangkat; implementasi cleanup belum dinyatakan selesai. Jangan memasukkan rahasia ke workspace atau prompt; provider dapat menerima file yang dibaca agent.

Snapshot mencakup file reguler dan executable bit, tidak mencakup `.git`, symlink, atau direktori kosong. Diff MVP menampilkan isi sebelum/sesudah, bukan hunk Git. Restore preflight menolak perubahan isi/mode dan konflik path; kegagalan I/O saat penulisan tetap dapat menghasilkan restore parsial. Task yang mati tanpa baseline akhir tidak dapat direstore otomatis. Tidak ada terminal interaktif, editor penuh, login GitHub, atau build Android di dalam aplikasi.

Metadata sesi menggunakan JSON privat dengan `AtomicFile` (maksimum 100 sesi, 8 MiB/sesi), bukan Room: format kecil ini menjaga penulisan atomik tanpa migrasi basis data pada MVP. Snapshot menyalin maksimum 100 MiB data/task; batas total 512 MiB diperiksa sebelum task. Hash akhir disimpan atomik di snapshot (metadata dibatasi 100 MiB) sebelum referensinya disimpan ke sesi, sehingga proyek dengan banyak file tidak menghabiskan batas JSON percakapan. Baseline inline dari sesi lama tetap didukung. ZIP maksimum 100 MiB/20.000 entry, viewer 1 MiB, task 15 menit. Drawer riwayat menyediakan hapus chat dan cleanup snapshot dengan konfirmasi; cleanup hanya menghapus snapshot yang tidak dirujuk sesi tersimpan dan dibatalkan bila ada sesi yang tidak dapat dibaca. File proyek tidak dihapus. Tidak ada cleanup otomatis.

## Persiapan dan pemeriksaan

Gunakan JDK 21, Android SDK platform 36, NDK 27.2.12479018 (`ANDROID_NDK_HOME`), dan Gradle wrapper 8.13. NDK membangun helper ownership milik aplikasi untuk kedua ABI; binary Codex, Code Mode host, dan PRoot terpin tidak dipatch. Builder runtime memerlukan CPython, PRoot, dan QEMU opsional dengan versi **dan SHA-256 tepat** dalam `runtime-tools-lock*.json`; lock saat ini berasal dari Termux ARM64. Python/curl host lain tidak dapat menggantikannya. Unduhan runtime/cache/binary tidak dimasukkan ke git.

```sh
python3 tools/prepare_runtime.py --abi arm64-v8a
./gradlew -PcoreOnly :core:test
./gradlew :app:compileStandaloneDebugKotlin :app:compileMinimalDebugKotlin
python3 -m unittest discover -s tools -p 'test_*.py' -v
```

Tes Python memakai manifest APK biner hasil kompilasi Android SDK platform 36/build-tools 35.0.0 dan memanggil `aapt2` sebenarnya. Setel `ANDROID_HOME` atau `ANDROID_SDK_ROOT`; `AAPT2`/`--aapt2` dapat menunjuk executable pengganti pada host ARM64. Verifier membandingkan versi manifest APK dengan metadata Gradle dan nomor build.

Pada host Android/Termux dengan proot tersedia, probe berikut memakai runtime nyata dan provider fixture lokal tanpa kredensial pengguna:

```sh
python tools/runtime_probe.py
python tools/stream_probe.py
python tools/stream_probe.py --interrupt
python tools/stream_probe.py --tool
python tools/execution_policy_probe.py --codex /path/to/rootfs/usr/local/bin/codex --rootfs /path/to/rootfs --output-dir .runtime/execution-policy
```

Persiapan runtime juga memeriksa subset schema app-server dan menjalankan probe kebijakan dengan executor terpin sebelum input APK diaktifkan. Penambahan field upstream boleh kompatibel; hilangnya kebijakan atau kontrak persetujuan yang dipakai APK menggagalkan gate. Probe memakai fixture lokal dan memverifikasi hash executable sebelum/sesudah; hasil Termux bukan bukti grant root untuk UID APK.

Upgrade Codex dilakukan sebagai perubahan lock upstream terpisah: verifikasi download, generate/check schema, jalankan suite dan probe kedua ABI, lalu acceptance APK tanpa root serta root untuk root manager yang didukung sebelum build distribusi. Perubahan schema ditangani pada adapter/config APK; perubahan su/SELinux ditangani pada launcher. Executable Codex dan Code Mode host tetap resmi tanpa patch.

Lihat `docs/VALIDATION.md` untuk bukti dan keterbatasan pengujian. Workflow menargetkan delapan APK: `arm64-v8a` / `x86_64` × `standalone` / `minimal` × `debug` / `release`. Nama: `coding-sachet-0.1.0-dev.N-<abi>-<standalone|minimal>-<debug|release>.apk`, dengan `SHA256SUMS.txt`, tag `v0.1.0-dev.N`, dan `versionCode=N`. Runtime dipersiapkan sekali per ABI lalu dipakai empat varian. Build Ubuntu memeriksa APK akhir, metadata, native ELF, checksum, kesetaraan manifest/native antardistribusi, fingerprint release, dan manifest non-debuggable.

Tahap persiapan membutuhkan runner terisolasi berlabel `coding-sachet-runtime-termux-arm64` yang benar-benar menyediakan executor terpin dan dukungan Actions; runner ini belum diprovisikan/diverifikasi. Workflow tidak mengganti pin otomatis pada Ubuntu. Hanya job publikasi memiliki `contents:write`. Resource pada tag `runtime-<bundleId>-<abi>` diterbitkan terlebih dahulu; unduhan ulang **tanpa token/login** wajib cocok SHA-256 dan ukuran manifest sebelum APK boleh terbit. Asset yang sudah ada dengan bytes berbeda menggagalkan publikasi, tanpa `--clobber`; resource lama harus dipertahankan untuk APK lama. Repo privat/URL 404 tidak memenuhi gate minimal. URL aktual masih 404 saat pemeriksaan lokal; belum ada publikasi yang diklaim berhasil.

Standalone memuat tiga arsip runtime untuk setup offline; minimal mengunduhnya melalui HTTPS saat setup awal. Keduanya menyertakan native bootstrap, manifest, dan lisensi yang sama. Cache diverifikasi ulang berdasarkan ABI/bundle/hash; kegagalan atau pembatalan membuang `.part` dan mempertahankan resource lengkap yang valid. Retry mengunduh ulang resource yang belum lengkap; repair memakai cache valid dan staging baru, lalu probe tool sebelum aktivasi atomik. Runtime lama dipertahankan jika setup gagal. Pergantian flavor dengan ABI, bundle, dan sertifikat yang sama memakai instalasi/runtime yang sama; debug dan release memakai sertifikat berbeda, sehingga tidak dapat saling upgrade langsung.

Arsip ARM64 berjumlah 261.705.647 byte dan memerlukan 713.242.250 byte setelah diekstrak. Saat upgrade, installer memeriksa ruang untuk arsip yang belum ada di cache, hasil ekstraksi lengkap, dan cadangan 100 MiB. Runtime lama dan data proyek tetap memakai ruang selama proses ini. Chat kedua flavor memerlukan koneksi provider.

Release selalu mengaktifkan minify/obfuscation R8 dan resource shrinking, termasuk ketika dibangun lokal tanpa konfigurasi signing. Debug tetap tidak diminify. CI menolak release tanpa `mapping.txt` dan menyimpan mapping **per flavor dan ABI** sebagai artifact `coding-sachet-<abi>-r8-N` selama 90 hari. Unduh dan arsipkan mapping build yang didistribusikan sebelum artifact kedaluwarsa.

### Signing release di GitHub Actions

Tambahkan empat repository Actions secrets melalui Settings → Secrets and variables → Actions:

| Secret | Nilai |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Seluruh file keystore release JKS/PKCS12 yang di-encode base64, misalnya dengan `base64 -w0 release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | Password keystore |
| `ANDROID_KEY_ALIAS` | Alias private key di dalam keystore |
| `ANDROID_KEY_PASSWORD` | Password private key |

Gunakan keystore release yang sama untuk kedua ABI dan build selanjutnya. CI tidak membuat key baru setiap run dan tidak memakai debug key sebagai pengganti. Jika secret belum lengkap atau base64 tidak valid, workflow berhenti sebelum build/publikasi. Key didecode dengan permission `0600` ke `RUNNER_TEMP`, dipakai melalui environment Gradle, lalu dihapus pada langkah `always()`. Key/password tidak dimasukkan ke repository, artifact, atau Gradle command line. Simpan backup keystore dan password secara terpisah; kehilangan key menghalangi upgrade dengan identitas signing yang sama.

Build release lokal memakai environment `ANDROID_KEYSTORE_PATH` (path ke file keystore), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, dan `ANDROID_KEY_PASSWORD`, lalu `./gradlew :app:assembleStandaloneRelease :app:assembleMinimalRelease -PruntimeAbi=arm64-v8a`. Semua empat environment harus diisi bersama. Tanpa environment signing, Gradle lokal tetap dapat membuat release unsigned; workflow CI mewajibkan credentials dan menolak output tanpa signature yang benar.

Untuk build satu ABI secara lokal, pasangkan parameter persiapan dan Gradle:

```sh
RUNTIME_QEMU=/path/to/pinned/qemu-x86_64 python3 tools/prepare_runtime.py --abi x86_64
./gradlew :core:test :app:assembleMinimalDebug -PruntimeAbi=x86_64 -PbuildNumber=4
# Resolve the actual APK filename from app/build/outputs/apk/minimal/debug/output-metadata.json.
python3 tools/verify_apk.py /path/from/output-metadata.apk --abi x86_64 --distribution minimal --build-number 4
```

Default lokal adalah ARM64. Jangan memakai assets hasil persiapan ABI lain; installer dan verifikasi CI menolak ketidakcocokan. Blocker sandbox yang tercatat belum terselesaikan. Signing debug dapat berubah antar-run CI. Debug dan release menggunakan application ID yang sama tetapi key berbeda: perpindahan dari debug ke release memerlukan backup lalu uninstall aplikasi debug; upgrade antar-release membutuhkan key yang sama. Tidak ada release produksi atau signing key pribadi yang disertakan.

Untuk menguji Xingchi, masukkan key dan model yang memang tersedia di akun melalui Settings, sesuaikan path Base URL jika diwajibkan provider, kemudian Test connection. Jangan commit key atau mengirimkannya melalui chat. Model pada fixture hanyalah nama untuk pengujian protokol, bukan rekomendasi model Xingchi.

## Native coding chat

Composer menyediakan pilihan model dan effort berdasarkan `model/list` Codex 0.174.0. Gunakan **Muat kemampuan native** untuk membaca metadata; daftar ini bukan bukti bahwa provider kustom mendukung setiap model. Effort tidak ditebak jika metadata tidak tersedia. Pilihan disimpan per chat dan dikirim pada turn berikutnya. Konfigurasi model provider di Settings tetap tersedia sebagai fallback.

Toggle **Plan / Build** memakai collaboration mode native `plan` / `default`, dengan instruksi bawaan Codex. Kontrol hanya aktif jika runtime melaporkan kedua mode dan model native telah dipilih. Ini fitur experimental app-server; kegagalan discovery menonaktifkan kontrol, tanpa emulasi prompt. Mode tidak mengganti sandbox/approval policy dan berpindah mode tidak otomatis mengirim prompt. Pertanyaan native `item/tool/requestUserInput` dapat dijawab di chat.

Tool card menampilkan item dan delta native, dapat diperluas untuk output/diff, exit code atau durasi jika tersedia. Output dibatasi 16.000 karakter per item dan 100 item saat ini; API key aktif disensor. Kartu bersifat sementara, bukan riwayat tool persisten.

Mengetik `/` menampilkan aksi compact thread yang mengirim `thread/compact/start`; ini bukan dispatcher seluruh slash command TUI. Slash command lain ditolak, dan dukungan mention file `@` belum diaktifkan karena kontrak native belum terverifikasi. Teks `@` biasa tetap teks biasa; tidak ada isi file yang disisipkan otomatis. Dukungan tambahan yang memerlukan workaround bridge harus disetujui dahulu.

Kembali dari pilihan native ke konfigurasi provider memakai aksi **Chat baru · konfigurasi provider**, karena override model/mode native dapat bertahan pada thread lama. Riwayat chat lama tetap tersedia. Jika metadata pilihan tersimpan tidak tersedia, pengiriman dihentikan sebelum snapshot/prompt disimpan; muat ulang kemampuan atau gunakan aksi chat provider baru. Mengganti model mempertahankan mode yang dipilih; pilihan effort Default memakai default dari metadata jika tersedia.

## Setup pertama dan mode chat

Runtime mulai dipasang otomatis saat aplikasi dibuka. Kartu setup menunjukkan progres penyiapan berkas, lalu tahap verifikasi, ekstraksi, dan pemeriksaan alat. Standalone membawa arsip di APK. Minimal memerlukan internet untuk arsip yang belum ada di cache. Base URL dan API key bisa diisi sambil menunggu. Uji koneksi dan simpan tersedia setelah operasi aktif selesai.

Jika pemasangan gagal atau dibatalkan, tarik ke bawah dari bagian atas halaman setup atau **Pengaturan → Runtime** untuk mencoba lagi. TalkBack menyediakan aksi **Coba lagi pemasangan** pada halaman yang sama.

Tab **Plan** dan **Build** berada di atas kolom pesan. Pilih model agar mode yang didukung dapat dipilih. Saat mengedit pesan lama, gunakan **Batal edit** di samping tab untuk mengembalikan draft sebelumnya.

## Integrasi, riset web, dan preview frontend

Di **Pengaturan → Integrasi**, isi nama server dan URL HTTPS tanpa kredensial, query, atau fragmen. Pilih **Tambah server → Simpan → Uji koneksi MCP**. Gunakan **Login** jika layanan meminta autentikasi. **Muat katalog** menampilkan plugin, aplikasi, dan server MCP secara terpisah. Untuk memeriksa koneksi, minta agent memakai satu tool baca-saja dan periksa hasilnya setelah aplikasi dimulai ulang.

Pilih riset `Native`, `MCP`, atau `Otomatis`. Pencarian Brave memerlukan akun dan API key Brave yang disimpan terenkripsi melalui Android Keystore, terpisah dari key model. Adapter MCP dapat membaca URL HTTPS publik tanpa key pencarian. Untuk preview pada sesi non-root, aktifkan **Preview browser** lalu **Simpan**.

Runtime mempin Node.js `v24.24.0`, npm/npx `11.21.3`. Di workspace frontend, agent dapat menjalankan `npm ci` dan `npm run build` memakai lockfile proyek; cache npm harus tersedia untuk pemasangan offline. Preview membaca output `dist/` dari proyek aktif. Mode `dev/` meluncurkan Vite pada loopback sebagai proses milik sesi, hanya untuk sesi aplikasi non-root; menutup preview atau sesi menghentikannya. Tools browser menyediakan snapshot DOM, klik, isi form, wait, dan screenshot. Fixture Vite membuktikan alur lokal ARM64; website publik, HMR/WebSocket, penerimaan screenshot oleh model, serta alur penuh pada perangkat APK belum diverifikasi.

Standalone membundel arsip runtime; Minimal mengunduh bundle melalui HTTPS saat setup. Nilai resource terkini dan kebutuhan storage preflight tercatat di bagian verifikasi Task 6 pada `docs/VALIDATION.md`. Build fixture frontend tersedia di `tools/fixtures/vite`.
