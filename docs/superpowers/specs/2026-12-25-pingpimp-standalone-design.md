# PingPimp: modul Magisk mandiri dan aplikasi remote

Status: rancangan untuk persetujuan, berdasarkan `feat/pingtweakd-daemon` pada `77a0c7b`.

## Tujuan

Pengguna memilih satu ZIP seperti [AZenith](https://github.com/Liliya2727/AZenith/tree/f53c6f738fa271335f43eea5dfdf8e0830265c8e). Nama file biner harus persis `PingPimp`. Modul Magisk menjalankan semua tweak jaringan di Rust. Aplikasi `org.pingpimp` menyediakan remote, tampilan status, dan Merge VPN. Pengguna dapat menutup, menghentikan paksa, atau menghapus APK tanpa mematikan tweak yang sudah diaktifkan. Merge tetap memerlukan aplikasi dan izin VPN Android.

## Pendekatan

1. **Satu ZIP, dipilih pengguna.** ZIP membawa `PingPimp.apk` dan executable Rust terpisah. Installer mencoba memasang atau memperbarui aplikasi. Modul bisa berjalan meski instalasi APK gagal. Ukuran ZIP bertambah, tetapi pengguna cukup memilih satu berkas di Magisk.
2. **ZIP dan APK dipasang terpisah.** Pengguna bebas melewatkan APK, tetapi harus mencocokkan dan memasang dua berkas agar remote bisa digunakan.

Saat ini `service.sh` mengambil biner dari APK saat boot dan Kotlin menjalankan sebagian keputusan tuning. Kedua ketergantungan itu harus dihapus. Rancangan ini mengikuti pemisahan komponen AZenith. PingPimp cukup memakai satu daemon untuk pemantauan dan eksekusi jaringan. Fitur gaming, pengaturan CPU khusus AZenith, perubahan desain visual dan dukungan root manager tambahan di luar lingkup.

## Struktur yang diusulkan

```text
archconfig/           skema, nilai awal, tabel preset dan migrasi Rust
archdaemon/           crate Rust dari rust/pingtweak, target bin PingPimp
mainfiles/            sumber modul Magisk dari module/
  module.prop, customize.sh, post-fs-data.sh, service.sh
  action.sh, uninstall.sh, restore.sh, sepolicy.rule
  system/bin/         tujuan biner hasil build
manager/              proyek Gradle Android, termasuk app/ dan wrapper
rust/netmerge/        pustaka JNI Merge yang sudah ada
```

`archconfig` adalah pustaka lokal yang ditautkan ke daemon. Pertahankan batas dependensi eksternal Rust saat ini (`libc`). Pertahankan sumber dan perilaku `libnetmerge`, paket Android, kunci penandatanganan serta data aplikasi. Berkas lokal seperti `local.properties` tidak masuk Git. Perbarui referensi path dalam build lokal, pengujian, CI, aturan ignore, rilis, dan dokumentasi. Jangan memasukkan artefak terkompilasi ke Git.

## ZIP, instalasi, dan pembaruan

- Satu `PingPimp-<versi>.zip` per varian dengan isi `mainfiles/` langsung di akar ZIP, `system/bin/PingPimp`, `PingPimp.apk` bertanda tangan, dan `apk.sha256` dari APK final. Pisahkan keluaran debug dan release. Telegram dan GitHub Release mendistribusikan satu ZIP per rilis. APK di dalamnya bisa diekstrak untuk pemasangan manual. Versi modul dan APK harus sama; gunakan nomor versi proyek dan naikkan kode versi untuk rilis pembaruan.
- Pertahankan ID internal `pingtweakd` agar Magisk memperbarui modul yang ada. Nama tampilan, biner Cargo, nama proses, pemanggilan CLI dan hasil build memakai `PingPimp`. Tetap ARM64, Android API 26+, Magisk 27+. Pertahankan alignment 16 KiB dan pemeriksaan ELF. APK hanya memuat `libnetmerge.so` sebagai pustaka Rust. Cegah `libpingtweak.so` lama ikut terkemas dari direktori build lokal.
- Installer memeriksa ABI, versi Magisk, kelengkapan paket, dan integritas berkas sebelum pemasangan. Set biner milik root, mode 0755. Magisk menyediakan `/system/bin/PingPimp` secara systemless. `service.sh` menjalankan `"$MODDIR/system/bin/PingPimp" daemon` agar jalur sumber pasti. Tidak ada ekstraksi dari aplikasi, penulisan langsung ke partisi sistem, atau penantian APK di jalur boot.
- Coba pasang APK bawaan sebagai aplikasi biasa melalui pembaruan Android yang mempertahankan data. Jangan menghapus APK lama, memaksa downgrade, mengubah izin VPN, atau memasang ulang setiap boot. Saat tanda tangan berbeda atau Package Manager belum siap, laporkan kegagalan beserta cara memasang APK dari ZIP dan lanjutkan pemasangan modul. `action.sh` membuka aplikasi jika tersedia dan memberi arahan bila belum dipasang.

## Pemilik konfigurasi dan eksekusi

- Rust memiliki konfigurasi yang diinginkan, keadaan aktual, tabel preset, klasifikasi aplikasi, pemantauan, pengambilan keputusan Smart Auto, eksekusi, serta jurnal pemulihan. Mulai satu proses saat boot dengan kunci PID dan restart terbatas saat gagal. Jalankan jadwal secara independen dari koneksi IPC. Koneksi, pemutusan dan permintaan lambat tidak boleh menghentikan pemantauan. Hapus penyerahan kendali `tuning start/stop` ke Kotlin.
- Gunakan kembali implementasi tweak Rust yang sudah ada. Pindahkan aturan Kotlin terkait preset, deteksi aplikasi depan, konfirmasi transisi, throughput, kondisi jaringan, layar dan daya, pemeriksaan kesehatan jaringan, pemilihan TCP, MTU, DNS, IPv6, firewall dan seluruh sakelar ke Rust. Pertahankan perlindungan hotspot dan VPN, pengurangan frekuensi saat idle, serta pemeriksaan ulang aturan firewall. Uji terhadap perilaku `AdaptiveEngine`, `TweakEngine`, `KernelTuner`, `AppFirewall`, `DnsController`, `AppClassifier` dan `PresetTable` sebelum menghapus pemilik Kotlin. Bila data Android tidak tersedia, gunakan nilai terakhir yang valid atau lewati keputusan yang tidak aman dan laporkan statusnya.
- Pertahankan `/data/adb/pingpimp/config.json`, jurnal undo, cadangan APN/IPv6, dan log diagnostik yang sudah didokumentasikan. Impor konfigurasi lama sekali secara atomik. Jangan menimpa cadangan pertama atau memercayai tabel sysctl kiriman APK. Pada instalasi baru tanpa konfigurasi, daemon siap menerima perintah dengan semua perubahan jaringan nonaktif. Saat upgrade, jalankan kembali preferensi yang sudah dipilih. Pilihan lama `runInBackground` mengatur penerapan ulang otomatis setelah boot; masa hidup proses daemon selalu milik Magisk. Jika opsi mati, tunggu perintah aktif pengguna setelah boot. Tutup APK saja tidak mengubah konfigurasi.
- Saat penerapan otomatis dimatikan, boot berikutnya masuk ke status jeda. Mengubah satu pengaturan hanya menyimpan preferensi saat jeda. Tombol “Terapkan sekarang” mengaktifkan seluruh konfigurasi hingga reboot berikutnya. Mematikan opsi boot tidak membatalkan sesi berjalan. Membuka aplikasi atau menyambungkan ulang IPC tidak memulai sesi.
- Pada koneksi pertama setelah upgrade, selalu impor cadangan lama yang valid dari APK melalui IPC bertipe sebelum mengizinkan penulisan dari remote, termasuk ketika konfigurasi daemon sudah ada. Pisahkan cadangan dari preferensi. Simpan data pemulihan asli DNS, TCP dan sysctl lama secara atomik dan idempoten. Jika snapshot pertama daemon sudah memuat nilai hasil tweak aplikasi lama, prioritaskan cadangan asli pra-migrasi untuk pemulihan akhir. Pertahankan kedua rekaman apabila asal nilainya tidak jelas, laporkan konflik dan jangan menghapus data terkait sebelum terselesaikan. Tunggu konfirmasi penyimpanan sebelum menandai impor selesai. Saat upgrade ingatkan pengguna untuk membuka APK sekali sebelum menghapusnya: jika APK dihapus sebelum transfer, nilai yang hanya tersimpan di data privat aplikasi tidak dapat dipulihkan.
- Hanya tawarkan impor preferensi aplikasi lama jika belum ada konfigurasi pengguna di daemon. Nilai awal otomatis tidak dihitung sebagai konfigurasi pengguna. Preferensi daemon yang sudah ada menang saat terjadi konflik. Saat koneksi ulang, baca status terlebih dahulu. Kirim perubahan eksplisit pengguna saja. Tampilkan perubahan tertunda atau gagal secara jelas tanpa menulis ulang konfigurasi daemon dari cache kosong.

## Remote, IPC dan Merge

- Pertahankan Unix socket privat milik aplikasi, verifikasi UID peer kedua arah, package dan hash APK bawaan sebelum menerima perintah. Pemeriksaan APK berlaku saat autentikasi remote saja. Tanpa APK yang cocok daemon tetap memakai konfigurasi terakhir. Jangan membuka socket jaringan atau menambahkan izin SELinux luas.
- Gunakan handshake berversi yang membedakan remote baru dari protokol lama, permintaan dengan ID, batas ukuran dan timeout, respons serta event status. Tolak versi yang tidak cocok tanpa mengubah konfigurasi. Batasi antarmuka aplikasi ke pengaturan tingkat fitur, pembacaan status, diagnostik dan pemulihan eksplisit. Perintah CLI tingkat rendah tetap lokal. Tidak ada shell bebas di IPC.
- Hapus loop tuning Kotlin, foreground service tweak dan pemanggilan langsung operasi kernel dari aplikasi. Pertahankan UI yang ada untuk kendali, diagnostik, status dan log, beserta preferensi tampilan. Tampilkan keadaan terputus dengan petunjuk memasang ZIP yang cocok. Pertahankan `MergeVpnService`, auto-start VPN, dan fungsi JNI. Deteksi hotspot untuk Merge tetap tersedia melalui permintaan diagnostik jika daemon aktif. Kegagalan koneksi daemon tidak boleh memblokir Merge.
- Ganti label pengaturan latar belakang dengan “Terapkan tweak saat boot”. Sembunyikan opsi notifikasi service tweak yang sudah tidak berlaku. Pertahankan notifikasi wajib Merge VPN. Perbarui teks terkait di semua bahasa aplikasi. Status harus membedakan konfigurasi tersimpan dari tweak yang sudah diterapkan.

## Penghapusan dan pemulihan

Menghapus APK melalui Android hanya melepas remote dan Merge. Aksi eksplisit pemulihan dan penghapusan lengkap di aplikasi harus menjelaskan efeknya, menghentikan Merge, menunggu aksi yang berjalan, memulihkan perubahan lalu menandai modul untuk dihapus dan meminta penghapusan aplikasi. Hentikan penghapusan lengkap jika pemulihan gagal. Menghapus modul melalui Magisk memulihkan perubahan sesudah layanan Android siap dan membiarkan aplikasi tersedia untuk Merge. Pertahankan mekanisme pemulihan pada boot berikutnya untuk kegagalan sementara, termasuk hotspot aktif. Jangan menghapus data pemulihan sebelum sukses. Menonaktifkan modul menghentikan startup pada boot berikutnya; perubahan persisten mungkin masih memerlukan pemulihan eksplisit.

## Bukti penerimaan

- Uji Rust untuk migrasi, idempotensi, seluruh preset dan sakelar, kegagalan sebagian, transisi Smart Auto dan pemulihan. Sertakan kasus konfigurasi daemon yang sudah ada dengan cadangan asli hanya di APK dan boot dalam keadaan jeda hingga aktivasi eksplisit. Uji bahwa timer tetap bekerja tanpa aplikasi, selama koneksi remote dan sesudah koneksi terputus. Uji autentikasi gagal dan ketidakcocokan protokol tanpa mengubah state.
- Uji JVM untuk remote, reconnect, tampilan offline dan kontrol Merge. Pastikan tidak ada `su`, service tuning, salinan mesin kebijakan, atau pustaka tweak dalam APK. Jalankan build Android, lint dan tes rilis offline.
- Periksa ZIP akhir, ELF, tanda tangan APK, hash, mode file instalasi, nama persis `system/bin/PingPimp`, serta jalur ketika pemasangan APK berhasil, gagal, atau bertabrakan tanda tangan. Uji pembaruan modul lama, pemulihan tertunda dan pembersihan aman.
- Pisahkan hasil lokal dari pengujian Android dengan Magisk: boot dengan dan tanpa APK, akses SELinux, proses tunggal, remote, force-stop, penghapusan APK, Smart Auto, Merge bersamaan, reboot, pembaruan dan uninstall. Jangan memasang atau memublikasikan artefak tanpa izin.

Pembagian file internal Rust, implementasi pemantauan Android, penjadwalan dan rincian format IPC diserahkan kepada pelaksana dengan syarat perilaku dan batasan di atas terjaga.
