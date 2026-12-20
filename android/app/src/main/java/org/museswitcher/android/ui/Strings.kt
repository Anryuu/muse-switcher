package org.museswitcher.android.ui

import java.util.Locale

/**
 * Lightweight language helper supporting "system" | "id-ID" | "en-US" | "zh-CN".
 *
 * Call sites keep using [bi] with Chinese/English pairs. Indonesian is layered
 * on top: when the resolved language is Indonesian, the English text is looked
 * up in [ID_STRINGS] (exact match) or [ID_PATTERNS] (for interpolated text),
 * falling back to English when a string has not been translated yet.
 */
object AppLang {
    @Volatile
    private var currentPref: String = "system"

    /** Resolves a stored preference to "id", "en", or "zh". */
    fun resolve(languagePref: String): String = when (languagePref.lowercase(Locale.ROOT)) {
        "id-id", "id", "in-id", "in" -> "id"
        "zh-cn", "zh" -> "zh"
        "en-us", "en" -> "en"
        else -> when (Locale.getDefault().language.lowercase(Locale.ROOT)) {
            "zh" -> "zh"
            // Android may report Indonesian as legacy "in" or modern "id".
            "id", "in" -> "id"
            else -> "en"
        }
    }

    fun isIndonesian(languagePref: String): Boolean = resolve(languagePref) == "id"

    /**
     * True unless the resolved language is Chinese. Indonesian returns true so
     * call sites pick the English source string, which [bi] then translates.
     * Also records the preference so [bi] knows the active language.
     */
    fun isEnglish(languagePref: String): Boolean {
        currentPref = languagePref
        return resolve(languagePref) != "zh"
    }

    fun bi(isEn: Boolean, zh: String, en: String): String = when {
        resolve(currentPref) == "id" -> translateId(en)
        isEn -> en
        else -> zh
    }

    /** Translates one English UI string to Indonesian, falling back to English. */
    fun translateId(en: String): String {
        ID_STRINGS[en]?.let { return it }
        for ((pattern, replacement) in ID_PATTERNS) {
            if (pattern.matches(en)) return pattern.replace(en, replacement)
        }
        return en
    }

    // Interpolated strings (already filled in at the call site), most specific first.
    private val ID_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("""^Downloading & verifying SHA-256 \((\d+)%\)…$""") to "Mengunduh & memverifikasi SHA-256 ($1%)…",
        Regex("""^Downloading & verifying \((\d+)%\)…$""") to "Mengunduh & memverifikasi ($1%)…",
        Regex("""^Compatibility mode: System WebView is (.+)\. Cookie snapshot isolation is active and usable; updating Android System WebView to 119\+ enables native multi-profile switching\.$""") to
            "Mode kompatibilitas: System WebView saat ini $1. Isolasi snapshot cookie aktif dan bisa dipakai; memperbarui Android System WebView ke 119+ akan mengaktifkan peralihan multi-profil bawaan.",
        Regex("""^Legacy WebView \((.+)\) detected; using Cookie snapshot fallback\. Update Android System WebView to 119\+ for native multi-profile isolation\.$""") to
            "WebView lama ($1) terdeteksi; memakai isolasi snapshot cookie. Perbarui Android System WebView ke 119+ untuk isolasi multi-profil bawaan.",
        Regex("""^Context filled into "(.+)" composer — tap Send to continue$""") to
            "Konteks sudah diisi ke kolom chat \"$1\" — ketuk Kirim untuk melanjutkan",
        Regex("""^Switched to "(.+)" and copied context to clipboard — paste once loaded$""") to
            "Beralih ke \"$1\" dan konteks disalin ke clipboard — tempel setelah halaman termuat",
        Regex("""^Delete "(.+)" and its isolated WebView session\? This cannot be undone\.$""") to
            "Hapus \"$1\" beserta sesi WebView terisolasinya? Tindakan ini tidak bisa dibatalkan.",
        Regex("""^Imported: \+(\d+) new, (\d+) updated, (\d+) sessions restored$""") to
            "Impor selesai: +$1 baru, $2 diperbarui, $3 sesi dipulihkan",
        Regex("""^Imported (\d+) cookies into "(.+)"$""") to "Berhasil mengimpor $1 cookie ke \"$2\"",
        Regex("""^Exported (\d+) encrypted accounts$""") to "Berhasil mengekspor $1 akun terenkripsi",
        Regex("""^Extracting context for "(.+)"…$""") to "Mengambil konteks untuk \"$1\"…",
        Regex("""^Deleted "(.+)" and its container$""") to "\"$1\" dan kontainernya sudah dihapus",
        Regex("""^"(.+)" already has the best quota$""") to "\"$1\" sudah punya kuota paling lega",
        Regex("""^Switched to "(.+)"(.*)$""") to "Beralih ke \"$1\"$2",
        Regex("""^Auto-approved: (.+)$""") to "Disetujui otomatis: $1",
        Regex("""^Already up to date \(v(.+)\)$""") to "Sudah versi terbaru (v$1)",
        Regex("""^Update (.+) available · Tap to install$""") to "Update $1 tersedia · Ketuk untuk memasang",
        Regex("""^Update Available: (.+)$""") to "Update Tersedia: $1",
        Regex("""^New version (.+) available$""") to "Versi baru $1 tersedia",
        Regex("""^Up to date \((.+)\)$""") to "Sudah terbaru ($1)",
        Regex("""^Version v(.+) · Open Source \(MIT\)$""") to "Versi v$1 · Open Source (MIT)",
        Regex("""^v(.+) · Native Multi-Profile Active$""") to "v$1 · Multi-Profil Bawaan Aktif",
        Regex("""^v(.+) · Update Android System WebView to 119\+$""") to
            "v$1 · Perbarui Android System WebView ke 119+",
        Regex("""^(\d+) isolated containers$""") to "$1 kontainer terisolasi",
        Regex("""^Muse Account (\d+)$""") to "Akun Muse $1",
        Regex("""^Inserted: (.+)$""") to "Disisipkan: $1",
        Regex("""^ \((\d+)% left\)$""") to " (tersisa $1%)",
        Regex("""^(\d+)% left$""") to "tersisa $1%",
        Regex("""^Downloading: (.+)$""") to "Mengunduh: $1",
        Regex("""^Saved to Downloads: (.+)$""") to "Tersimpan di folder Download: $1",
        Regex("""^Download failed: server rejected the request \(HTTP (\d+)\)$""") to
            "Unduhan gagal: server menolak permintaan (HTTP $1)",
        Regex("""^Downloading via system: (.+)$""") to "Mengunduh lewat sistem: $1",
        Regex("""^Download failed: (.+)$""") to "Unduhan gagal: $1",
        Regex("""^(.+) needs permission approval$""") to "$1 menunggu persetujuan izin",
        Regex("""^(.+) finished replying$""") to "$1 selesai membalas",
    )

    private val ID_STRINGS: Map<String, String> = mapOf(
        "2 (Light)" to "2 (Hemat)",
        "4 (Balanced)" to "4 (Seimbang)",
        "6 (Fast)" to "6 (Cepat)",
        "AES-256-GCM E2EE backup compatible with macOS & Windows clients." to
            "Backup E2EE AES-256-GCM yang kompatibel dengan klien macOS & Windows.",
        "Account Alias" to "Nama Akun",
        "Accounts" to "Akun",
        "Add First Muse Account" to "Tambah Akun Muse Pertama",
        "Add Muse Account" to "Tambah Akun Muse",
        "Add" to "Tambah",
        "Alerts & Auto-Update" to "Notifikasi & Update Otomatis",
        "Allow all tool & network requests" to "Izinkan semua permintaan tool & jaringan",
        "Allow installing unknown apps to finish the update" to
            "Izinkan pemasangan aplikasi tidak dikenal untuk menyelesaikan update",
        "App Password" to "Kata Sandi Aplikasi",
        "Appearance, Language & Engine" to "Tampilan, Bahasa & Mesin WebView",
        "Approval needed" to "Perlu persetujuan",
        "Auto-approve Muse tool requests" to "Setujui otomatis permintaan tool Muse",
        "Auto-approve safe tool prompts while always protecting logout & billing." to
            "Setujui otomatis prompt tool yang aman, sambil tetap melindungi logout & penagihan.",
        "Back" to "Kembali",
        "Background alerts enabled" to "Notifikasi latar belakang aktif",
        "Background reply & approval alerts" to "Notifikasi balasan & persetujuan di latar belakang",
        "Backup Passphrase (min 4 chars)" to "Frasa Sandi Backup (min. 4 karakter)",
        "Best Quota" to "Kuota Terbaik",
        "Blocked untrusted update URL" to "URL update tidak tepercaya diblokir",
        "Cancel" to "Batal",
        "Cannot read selected file" to "Tidak bisa membaca file yang dipilih",
        "Cannot write target file" to "Tidak bisa menulis file tujuan",
        "Check Updates" to "Cek Update",
        "Check for updates on launch" to "Cek update saat aplikasi dibuka",
        "Checking GitHub releases…" to "Mengecek rilis GitHub…",
        "Clicks Allow automatically when safe prompts appear" to
            "Mengklik Izinkan secara otomatis saat prompt aman muncul",
        "Close" to "Tutup",
        "Composer not found — open a chat first" to "Kolom chat tidak ditemukan — buka chat dulu",
        "Connection failed" to "Koneksi gagal",
        "Continue on Best Account" to "Lanjut di Akun Terbaik",
        "Create & Open" to "Buat & Buka",
        "Dark" to "Gelap",
        "Decrypting backup…" to "Mendekripsi backup…",
        "Delete Account Container" to "Hapus Kontainer Akun",
        "Delete" to "Hapus",
        "Desktop Browser User-Agent" to "User-Agent Browser Desktop",
        "Edit Account" to "Edit Akun",
        "Edit" to "Edit",
        "Enable 'Install unknown apps' — returning will resume installation" to
            "Aktifkan 'Pasang aplikasi tidak dikenal' — kembali ke sini untuk melanjutkan pemasangan",
        "Encrypted Sync (Mac / Win)" to "Sinkronisasi Terenkripsi (Mac / Win)",
        "Encrypting & pushing to WebDAV…" to "Mengenkripsi & mengunggah ke WebDAV…",
        "Encrypting backup…" to "Mengenkripsi backup…",
        "Encrypts all accounts and cookies with AES-256-GCM for macOS / Windows sync." to
            "Mengenkripsi semua akun dan cookie dengan AES-256-GCM untuk sinkronisasi macOS / Windows.",
        "Enter the backup passphrase to restore accounts, sessions, and quick prompts." to
            "Masukkan frasa sandi backup untuk memulihkan akun, sesi, dan prompt cepat.",
        "Export .musebackup" to "Ekspor .musebackup",
        "Export failed" to "Ekspor gagal",
        "Export" to "Ekspor",
        "Failed to launch installer" to "Gagal membuka pemasang",
        "Get notified when background replies finish; verify SHA-256 on in-app updates." to
            "Dapat notifikasi saat balasan latar belakang selesai; verifikasi SHA-256 pada update dalam aplikasi.",
        "Import .musebackup" to "Impor .musebackup",
        "Import Desktop .musebackup" to "Impor .musebackup Desktop",
        "Import failed" to "Impor gagal",
        "Import" to "Impor",
        "In-app update failed" to "Update dalam aplikasi gagal",
        "Includes direct connection & external network prompts" to
            "Termasuk prompt koneksi langsung & jaringan eksternal",
        "Dismiss" to "Tutup",
        "Download failed" to "Unduhan gagal",
        "Download failed: file too large or invalid" to "Unduhan gagal: file terlalu besar atau tidak valid",
        "Download failed: file too large" to "Unduhan gagal: file terlalu besar",
        "Download failed: empty file" to "Unduhan gagal: file kosong",
        "Download failed: could not fetch the file from the page" to
            "Unduhan gagal: file tidak bisa diambil dari halaman",
        "Only HTTPS downloads are supported here" to "Di sini hanya unduhan HTTPS yang didukung",
        "Install unknown apps permission not granted" to
            "Izin memasang aplikasi tidak dikenal belum diberikan",
        "Invalid cookie format" to "Format cookie tidak valid",
        "JSON / Netscape cookies.txt / Cookie Header" to "JSON / Netscape cookies.txt / Header Cookie",
        "Language / 界面语言" to "Bahasa / Language",
        "Language, theme, warm pool & WebView mode" to "Bahasa, tema, pool WebView & mode tampilan",
        "Later" to "Nanti",
        "Light" to "Terang",
        "Lock Timezone (optional)" to "Kunci Zona Waktu (opsional)",
        "More" to "Lainnya",
        "Muse Home" to "Beranda Muse",
        "New" to "Baru",
        "No available account to switch to" to "Tidak ada akun yang bisa dialihkan",
        "No browser app found to open link" to "Tidak ada aplikasi browser untuk membuka tautan",
        "No other healthy account available for handoff" to
            "Tidak ada akun sehat lain untuk serah-terima konteks",
        "No quick prompts yet. Tap New to add one." to "Belum ada prompt cepat. Ketuk Baru untuk menambah.",
        "Note (optional)" to "Catatan (opsional)",
        "Notification permission denied" to "Izin notifikasi ditolak",
        "Notify when a background account finishes replying or needs approval" to
            "Beri tahu saat akun latar belakang selesai membalas atau butuh persetujuan",
        "OS-level isolated WebView container per Muse account. Import an encrypted .musebackup from macOS/Windows to migrate all sessions in seconds." to
            "Kontainer WebView terisolasi di level OS untuk tiap akun Muse. Impor .musebackup terenkripsi dari macOS/Windows untuk memindahkan semua sesi dalam hitungan detik.",
        "Open Release Page" to "Buka Halaman Rilis",
        "Open Release" to "Buka Rilis",
        "Paste Cookies (optional)" to "Tempel Cookie (opsional)",
        "Pin" to "Sematkan",
        "Prefer \"Always Allow\"" to "Utamakan \"Selalu Izinkan\"",
        "Prompt Name" to "Nama Prompt",
        "Prompt Text" to "Isi Prompt",
        "Prompt when a new GitHub Release is available for in-app install" to
            "Tampilkan pemberitahuan saat ada Rilis GitHub baru untuk dipasang dari aplikasi",
        "Pull failed" to "Tarik data gagal",
        "Pull" to "Tarik",
        "Pulling & decrypting from WebDAV…" to "Menarik & mendekripsi dari WebDAV…",
        "Push failed" to "Unggah gagal",
        "Push" to "Unggah",
        "Quick Prompts (tap to insert)" to "Prompt Cepat (ketuk untuk menyisipkan)",
        "Quick Prompts" to "Prompt Cepat",
        "Reload Page" to "Muat Ulang Halaman",
        "Replying…" to "Sedang membalas…",
        "Restore from file" to "Pulihkan dari file",
        "Save Changes" to "Simpan Perubahan",
        "Save Prompt" to "Simpan Prompt",
        "Save encrypted file" to "Simpan file terenkripsi",
        "Server URL" to "URL Server",
        "Settings & Sync" to "Pengaturan & Sinkronisasi",
        "Settings" to "Pengaturan",
        "Sign in" to "Masuk",
        "Sync Passphrase (min 4 chars, same as Desktop)" to
            "Frasa Sandi Sinkronisasi (min. 4 karakter, sama seperti Desktop)",
        "Synced with Desktop via .musebackup / WebDAV" to
            "Tersinkron dengan Desktop lewat .musebackup / WebDAV",
        "System WebView Version" to "Versi System WebView",
        "System" to "Sistem",
        "Tap to sign in" to "Ketuk untuk masuk",
        "Test" to "Tes",
        "Testing WebDAV connection…" to "Menguji koneksi WebDAV…",
        "Theme" to "Tema",
        "Tool Auto-Approval" to "Persetujuan Tool Otomatis",
        "Turn off to prefer \"Allow Once\"" to "Matikan untuk mengutamakan \"Izinkan Sekali\"",
        "Unable to open file picker" to "Tidak bisa membuka pemilih file",
        "Update Now (In-App Install)" to "Update Sekarang (Pasang dari Aplikasi)",
        "Update Now" to "Update Sekarang",
        "Update check failed" to "Cek update gagal",
        "Useful on tablets or large screens" to "Berguna di tablet atau layar besar",
        "Username" to "Nama Pengguna",
        "Verified APK ready — return to app to install" to
            "APK terverifikasi siap — kembali ke aplikasi untuk memasang",
        "Warm WebView Pool Size" to "Jumlah WebView Siaga",
        "WebDAV Cloud Sync" to "Sinkronisasi Cloud WebDAV",
        "e.g. Main / Backup" to "mis. Utama / Cadangan",
        // Notification channel & alerts (Notifications.kt)
        "Muse Task & Approval Alerts" to "Notifikasi Tugas & Persetujuan Muse",
        "Notifies when a Muse account finishes responding or needs tool approval." to
            "Memberi tahu saat akun Muse selesai membalas atau butuh persetujuan tool.",
        "Tap to open Muse Switcher and review the request." to
            "Ketuk untuk membuka Muse Switcher dan meninjau permintaan.",
        "Tap to return to this account's conversation." to
            "Ketuk untuk kembali ke percakapan akun ini.",
    )
}
