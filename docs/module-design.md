# Desain modul PingPimp (module-test-v2)

## Tujuan
Tweak tetap berjalan walau aplikasi dimatikan. Dibangun ulang dari `main`.

## Pendekatan
- Daemon: crate `rust/pingtweak` (engine lama dipakai ulang) ditambah konfigurasi, kebijakan, dan loop
  adaptif hasil port dari Kotlin. Biner: `/system/bin/PingPimp`.
- Remote: aplikasi dan WebUI memanggil CLI yang sama lewat root (`set`, `status`, `log`, `apply`,
  `restore`). Daemon memantau `/data/adb/pingpimp/config.conf`. Tidak ada socket IPC.
  Alternatif yang tidak dipilih: Unix socket dengan autentikasi (dipakai di `module-test`), lebih banyak
  kode dan permukaan serangan untuk manfaat yang sama di sini.
- Instalasi: tombol volume memilih WebUI atau aplikasi; tanpa pilihan 60 detik berarti aplikasi.
- Merge tetap di aplikasi karena memakai `VpnService` Android; WebUI tidak bisa membuat VPN.

## Perbedaan perilaku dari aplikasi lama
- Kategori aplikasi untuk Smart Auto: daemon menebak dari nama paket; aplikasi menambahkan kategori
  Android saat Smart Auto diaktifkan. Mode WebUI hanya memakai tebakan nama.
- Notifikasi service tweak dan opsi menyembunyikannya dihapus.
- Versi pertama WebUI hanya berbahasa Indonesia dan Inggris.

## Belum diverifikasi
Boot di perangkat, pilihan tombol volume, SELinux, pemulihan saat uninstall, dan WebUI di root manager.
