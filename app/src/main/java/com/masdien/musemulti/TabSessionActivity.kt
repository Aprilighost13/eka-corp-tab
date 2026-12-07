package com.masdien.musemulti

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import java.io.File

/**
 * Sesi akun di mesin Gecko (Firefox) — jantung Eka Corp Tab.
 *
 * Satu activity untuk semua akun; pemisah antar akun adalah
 * contextId GeckoSession (identitas kontekstual): cookie dan
 * storage tiap slot terpisah di dalam satu profil Gecko, dan
 * tetap tersimpan antar kunjungan.
 *
 * v0.2:
 *  - Izin mikrofon/kamera diperbaiki: GeckoView meminta izin
 *    Android lewat onAndroidPermissionsRequest yang dulu tidak
 *    ditangani (bawaan = tolak), jadi mic tidak pernah bisa
 *    diizinkan. Sekarang ditangani penuh.
 *  - Impor cookie diperkuat: cookie ditanam content script
 *    Eka Bridge lewat document.cookie di partisi tab ini
 *    sendiri (pasti tepat), berjalan domain demi domain
 *    (muse.ai -> www.meta.com -> accountscenter.meta.com)
 *    dengan laporan toast; antrean impor hanya dihapus setelah
 *    benar-benar diterapkan.
 *  - Bilah foto akun di bawah layar untuk pindah akun cepat,
 *    dan bilah atas diberi bantalan status bar.
 */
class TabSessionActivity : AppCompatActivity() {

    private lateinit var slotId: String
    private var session: GeckoSession? = null
    private var canGoBack = false

    // ---- Impor cookie (v0.2) ----
    private var pendingImport: Map<String, String>? = null
    private var importHops: List<String> = emptyList()
    private var importHopIndex = 0
    private var importArmed = false
    private var importAnyDone = false
    private var importFinished = false
    private val importHandler = Handler(Looper.getMainLooper())
    private var hopTimeout: Runnable? = null
    private var importDeadline: Runnable? = null

    private var lastExportAt = 0L

    private data class PendingMedia(
        val audioSource: GeckoSession.PermissionDelegate.MediaSource?,
        val videoSource: GeckoSession.PermissionDelegate.MediaSource?,
        val callback: GeckoSession.PermissionDelegate.MediaCallback,
    )

    private var pendingMedia: PendingMedia? = null
    private var pendingAndroidPerm: GeckoSession.PermissionDelegate.Callback? = null
    private var pendingFilePrompt:
        Pair<GeckoSession.PromptDelegate.FilePrompt,
            GeckoResult<GeckoSession.PromptDelegate.PromptResponse>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        slotId = intent.getStringExtra(EXTRA_SLOT_ID)
            ?.takeIf { AccountRegistry.slotById(it) != null }
            ?: mostRecentSlotId()
            ?: AccountRegistry.slots.first().id

        val accountName = AccountStore.load(this).toMap()[slotId]
            ?: AccountRegistry.slotById(slotId)?.defaultName
            ?: slotId
        val role = AccountRoleStore.get(this, slotId)

        DashboardStore.markOpened(this, slotId)
        BadgeHelper.syncBadge(this)

        // Antrean impor cookie untuk akun ini (kalau ada).
        CookieImportStore.get(this, slotId)?.let { json ->
            try {
                val obj = JSONObject(json)
                val map = mutableMapOf<String, String>()
                for (key in obj.keys()) {
                    val value = obj.optString(key, "")
                    if (value.isNotBlank()) map[key] = value
                }
                if (map.isNotEmpty()) {
                    pendingImport = map
                    // muse.ai selalu pertama (rumah sesi ini),
                    // sisanya mengikuti urutan domain cadangan.
                    importHops = CookieStore.DOMAINS.filter { it in map }
                }
            } catch (_: Exception) {
            }
        }

        // Bersihkan berkas unggahan sementara sesi sebelumnya.
        try {
            File(cacheDir, "eka_uploads").listFiles()
                ?.forEach { it.delete() }
        } catch (_: Exception) {
        }

        setContentView(buildLayout(accountName, role))

        val geckoView = findViewById<GeckoView>(VIEW_ID_GECKO)
        val runtime = try {
            GeckoTab.runtime(this)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Mesin Firefox gagal dimuat di perangkat ini",
                Toast.LENGTH_LONG,
            ).show()
            finish()
            return
        }

        // Perbaikan mikrofon (v0.4): di v0.1 semua permintaan
        // izin media tertolak otomatis, dan Gecko MENYIMPAN
        // penolakan itu sebagai izin situs permanen untuk
        // muse.ai — akibatnya di v0.2/v0.3 mikrofon langsung
        // "blocked" tanpa dialog apa pun. Hapus izin situs
        // muse.ai yang tersimpan itu SEKALI (login/cookie
        // tidak ikut terhapus), supaya permintaan berikutnya
        // diproses segar oleh delegate izin yang sudah benar.
        try {
            val fixPrefs = getSharedPreferences("tab_fixes", MODE_PRIVATE)
            if (!fixPrefs.getBoolean("perm_reset_v04", false)) {
                runtime.storageController.clearDataFromBaseDomain(
                    "muse.ai",
                    StorageController.ClearFlags.PERMISSIONS,
                )
                fixPrefs.edit().putBoolean("perm_reset_v04", true).apply()
            }
        } catch (_: Exception) {
        }
        // Sekalian minta izin mikrofon Android di awal sesi
        // bila belum diberikan, supaya dialog sistem muncul di
        // momen tenang — bukan di tengah panggilan.
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_STARTUP_MIC,
            )
        }

        val settings = GeckoSessionSettings.Builder()
            .contextId(AccountRegistry.contextId(slotId))
            .useTrackingProtection(false)
            .build()
        val geckoSession = GeckoSession(settings)
        session = geckoSession
        installDelegates(geckoSession)
        geckoSession.open(runtime)
        geckoView.setSession(geckoSession)

        GeckoTab.domainDoneListener = { domain -> onImportDomainDone(domain) }

        if (pendingImport != null) {
            // v0.3: impor berjalan SENYAP — semua toast impor
            // dihapus atas keluhan Pak Bos (mengganggu padahal
            // sesi sudah login manual).
            tryArmImport()
            // Jembatan ekstensi mungkin baru tersambung sesaat
            // setelah runtime dibuat — coba persenjatai lagi.
            importHandler.postDelayed({ tryArmImport() }, 1500)
            importHandler.postDelayed({ tryArmImport() }, 4000)
            importDeadline = Runnable {
                if (!importFinished && !importAnyDone) finishImport(false)
            }
            importHandler.postDelayed(importDeadline!!, IMPORT_DEADLINE_MS)
        }

        geckoSession.loadUri(HOME_URL)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (canGoBack) session?.goBack() else finish()
                }
            },
        )
    }

    override fun onDestroy() {
        if (GeckoTab.domainDoneListener != null) GeckoTab.domainDoneListener = null
        hopTimeout?.let { importHandler.removeCallbacks(it) }
        importDeadline?.let { importHandler.removeCallbacks(it) }
        if (!importFinished && pendingImport != null) {
            // Impor belum tuntas: cabut persenjataan supaya tidak
            // menembak sesi lain; antrean tetap disimpan.
            GeckoTab.disarmImport()
        }
        session?.close()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Tata letak: bilah atas (kembali, foto, nama, ganti akun),
    // GeckoView di tengah, bilah foto akun di bawah (v0.2).
    // ------------------------------------------------------------------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildLayout(accountName: String, role: String): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121C1B"))
            // Bantalan status bar: bilah atas tidak lagi tertutup
            // ikon baterai/jam tablet (keluhan v0.1).
            val sbRes = resources.getIdentifier(
                "status_bar_height",
                "dimen",
                "android",
            )
            val sb = if (sbRes > 0) resources.getDimensionPixelSize(sbRes) else 0
            setPadding(0, sb, 0, 0)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.parseColor("#121C1B"))
        }
        val back = TextView(this).apply {
            text = "‹"
            textSize = 26f
            setTextColor(Color.parseColor("#63E08F"))
            setPadding(dp(8), 0, dp(10), 0)
            setOnClickListener { finish() }
        }
        bar.addView(back)
        val bitmap = loadPhotoBitmap(slotId)
        if (bitmap != null) {
            bar.addView(ImageView(this).apply {
                setImageBitmap(bitmap)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    marginEnd = dp(8)
                }
            })
        }
        val nameView = TextView(this).apply {
            text = if (role.isNotEmpty()) "$accountName · $role" else accountName
            textSize = 15f
            setTextColor(Color.parseColor("#E8F2EA"))
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        bar.addView(nameView)
        val switcher = TextView(this).apply {
            text = "Ganti akun"
            textSize = 13f
            setTextColor(Color.parseColor("#E08A3B"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { showAccountSwitcher() }
        }
        bar.addView(switcher)
        root.addView(bar)
        val geckoView = GeckoView(this).apply {
            id = VIEW_ID_GECKO
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        root.addView(geckoView)
        root.addView(buildBottomSwitcher())
        return root
    }

    /** Bilah foto akun melayang di bawah (v0.2): ketuk foto =
     * pindah ke sesi akun itu. Akun aktif ditandai oranye. */
    private fun buildBottomSwitcher(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        for ((id, name) in AccountStore.load(this)) {
            val isCurrent = id == slotId
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
                if (isCurrent) {
                    setBackgroundColor(Color.parseColor("#1E2A27"))
                }
                setOnClickListener { switchTo(id) }
            }
            val photo = loadPhotoBitmap(id)
            if (photo != null) {
                item.addView(ImageView(this).apply {
                    setImageBitmap(photo)
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                })
            } else {
                item.addView(TextView(this).apply {
                    text = name.firstOrNull()?.uppercase() ?: "?"
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#63E08F"))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                })
            }
            item.addView(TextView(this).apply {
                text = name
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(
                    Color.parseColor(if (isCurrent) "#E08A3B" else "#8FA89A"),
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
            })
            row.addView(item)
        }
        return HorizontalScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121C1B"))
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun loadPhotoBitmap(id: String): android.graphics.Bitmap? {
        val file = File(File(filesDir, "account_photos"), "$id.jpg")
        return if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
    }

    private fun switchTo(chosen: String) {
        if (chosen == slotId) return
        startActivity(
            Intent(this, TabSessionActivity::class.java)
                .putExtra(EXTRA_SLOT_ID, chosen),
        )
        finish()
    }

    private fun showAccountSwitcher() {
        val accounts = AccountStore.load(this)
        if (accounts.isEmpty()) return
        val labels = accounts.map { (id, name) ->
            val r = AccountRoleStore.get(this, id)
            if (r.isNotEmpty()) "$name · $r" else name
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Ganti akun")
            .setItems(labels) { _, which -> switchTo(accounts[which].first) }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Slot terakhir dibuka (untuk pintu masuk tanpa extra). */
    private fun mostRecentSlotId(): String? =
        AccountStore.load(this).map { it.first }.maxByOrNull {
            DashboardStore.getStats(this, it).lastOpenedAt
        }

    // ------------------------------------------------------------------
    // Delegasi GeckoSession
    // ------------------------------------------------------------------
    private fun installDelegates(geckoSession: GeckoSession) {
        geckoSession.navigationDelegate = TabNavDelegate(
            object : TabNavDelegate.Callback {
                override fun onLocation(url: String) {
                    // Heuristik status login sama seperti versi
                    // WebView: URL login/auth = sesi mati.
                    val lower = url.lowercase()
                    val onLoginPage = "login" in lower ||
                        "signin" in lower ||
                        "sign-in" in lower ||
                        "/auth" in lower
                    DashboardStore.setLoggedIn(
                        this@TabSessionActivity,
                        slotId,
                        !onLoginPage,
                    )
                }

                override fun onCanGoBackChanged(value: Boolean) {
                    canGoBack = value
                }
            },
        )
        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tryArmImport()
                captureCookiesThrottled()
            }
        }
        geckoSession.permissionDelegate = TabPermissionDelegate(
            object : TabPermissionDelegate.Host {
                override fun onAndroidPermissions(
                    permissions: Array<String>,
                    callback: GeckoSession.PermissionDelegate.Callback,
                ) {
                    val missing = permissions.filter {
                        ContextCompat.checkSelfPermission(
                            this@TabSessionActivity,
                            it,
                        ) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isEmpty()) {
                        callback.grant()
                        return
                    }
                    if (pendingAndroidPerm != null) {
                        callback.reject()
                        return
                    }
                    pendingAndroidPerm = callback
                    requestPermissions(
                        missing.toTypedArray(),
                        REQUEST_ANDROID_PERM,
                    )
                }

                override fun onMediaSources(
                    audioSource: GeckoSession.PermissionDelegate.MediaSource?,
                    videoSource: GeckoSession.PermissionDelegate.MediaSource?,
                    callback: GeckoSession.PermissionDelegate.MediaCallback,
                ) {
                    val missing = mutableListOf<String>()
                    if (audioSource != null &&
                        ContextCompat.checkSelfPermission(
                            this@TabSessionActivity,
                            Manifest.permission.RECORD_AUDIO,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        missing += Manifest.permission.RECORD_AUDIO
                    }
                    if (videoSource != null &&
                        ContextCompat.checkSelfPermission(
                            this@TabSessionActivity,
                            Manifest.permission.CAMERA,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        missing += Manifest.permission.CAMERA
                    }
                    if (missing.isEmpty()) {
                        // URUTAN grant() = (video, audio) — terbukti
                        // dari kode tes resmi GeckoView. v0.1–v0.4
                        // terbalik (audio dulu), jadi mikrofon selalu
                        // gagal walau semua izin sudah diberikan.
                        callback.grant(videoSource, audioSource)
                    } else {
                        pendingMedia =
                            PendingMedia(audioSource, videoSource, callback)
                        requestPermissions(
                            missing.toTypedArray(),
                            REQUEST_MEDIA,
                        )
                    }
                }
            },
        )
        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFilePrompt = prompt to result
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    // Hormati tipe yang diminta halaman (unggah
                    // gambar muse.ai meminta image/*) supaya
                    // pemilih langsung menampilkan galeri/foto.
                    val mimes = prompt.mimeTypes?.filter { it.isNotBlank() }
                        ?: emptyList()
                    type = when {
                        mimes.isEmpty() -> "*/*"
                        mimes.all { it.startsWith("image/") } -> "image/*"
                        mimes.size == 1 -> mimes[0]
                        else -> "*/*"
                    }
                    if (mimes.size > 1) {
                        putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
                    }
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, REQUEST_FILE)
                } catch (_: Exception) {
                    pendingFilePrompt = null
                    result.complete(prompt.dismiss())
                }
                return result
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_ANDROID_PERM) {
            val callback = pendingAndroidPerm ?: return
            pendingAndroidPerm = null
            val allGranted = grantResults.isNotEmpty() &&
                grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allGranted) callback.grant() else callback.reject()
            return
        }
        if (requestCode != REQUEST_MEDIA) return
        val pending = pendingMedia ?: return
        pendingMedia = null
        fun granted(permission: String): Boolean {
            val index = permissions.indexOf(permission)
            return index >= 0 &&
                grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED
        }
        val audioOk = pending.audioSource == null ||
            granted(Manifest.permission.RECORD_AUDIO)
        val videoOk = pending.videoSource == null ||
            granted(Manifest.permission.CAMERA)
        if (audioOk && videoOk) {
            pending.callback.grant(pending.videoSource, pending.audioSource)
        } else if (audioOk || videoOk) {
            pending.callback.grant(
                if (videoOk) pending.videoSource else null,
                if (audioOk) pending.audioSource else null,
            )
        } else {
            pending.callback.reject()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FILE) return
        val pending = pendingFilePrompt ?: return
        pendingFilePrompt = null
        val (prompt, result) = pending
        val uris = mutableListOf<Uri>()
        if (resultCode == RESULT_OK && data != null) {
            data.data?.let { uris += it }
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    uris += clip.getItemAt(i).uri
                }
            }
        }
        if (uris.isEmpty()) {
            result.complete(prompt.dismiss())
        } else {
            // GeckoView tidak bisa membaca content:// URI hasil
            // pemilih secara andal (izin bacanya milik activity,
            // proses Gecko gagal membukanya) — unggahan selalu
            // gagal diam-diam. Android Components (mesin Firefox)
            // menyiasatinya dengan MENYALIN berkas pilihan ke
            // berkas sementara lalu menyerahkan file:// URI-nya.
            // Lakukan hal yang sama persis.
            val fileUris = uris.map { toFileUri(it) ?: it }.toTypedArray()
            result.complete(prompt.confirm(this, fileUris))
        }
    }

    /** Salin isi URI pilihan ke berkas sementara di cache lalu
     * kembalikan file:// URI-nya; null bila penyalinan gagal. */
    private fun toFileUri(source: Uri): Uri? {
        return try {
            val dir = File(cacheDir, "eka_uploads").apply { mkdirs() }
            var name = "upload_${System.currentTimeMillis()}"
            contentResolver.query(
                source,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(
                        android.provider.OpenableColumns.DISPLAY_NAME,
                    )
                    if (idx >= 0) {
                        cursor.getString(idx)?.takeIf { it.isNotBlank() }
                            ?.let { name = it }
                    }
                }
            }
            val target = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            val input = contentResolver.openInputStream(source) ?: return null
            input.use { ins ->
                target.outputStream().use { out -> ins.copyTo(out) }
            }
            Uri.fromFile(target)
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Impor cookie (v0.2): persenjatai Eka Bridge, lalu jalan
    // domain demi domain. Content script menanam cookie di
    // partisi tab ini dan melapor per domain.
    // ------------------------------------------------------------------
    private fun tryArmImport() {
        if (pendingImport == null || importArmed || importFinished) return
        if (GeckoTab.armImport(pendingImport!!)) {
            importArmed = true
            scheduleHopTimeout()
        }
    }

    private fun currentHopDomain(): String? = importHops.getOrNull(importHopIndex)

    private fun scheduleHopTimeout() {
        hopTimeout?.let { importHandler.removeCallbacks(it) }
        hopTimeout = Runnable { advanceImportHop() }
        importHandler.postDelayed(hopTimeout!!, HOP_TIMEOUT_MS)
    }

    private fun onImportDomainDone(domain: String) {
        if (pendingImport == null || importFinished) return
        importAnyDone = true
        if (domain == currentHopDomain()) {
            advanceImportHop()
        }
    }

    private fun advanceImportHop() {
        if (importFinished) return
        importHopIndex++
        val next = currentHopDomain()
        if (next == null) {
            finishImport(true)
        } else {
            session?.loadUri("https://$next/")
            scheduleHopTimeout()
        }
    }

    private fun finishImport(success: Boolean) {
        if (importFinished) return
        importFinished = true
        hopTimeout?.let { importHandler.removeCallbacks(it) }
        importDeadline?.let { importHandler.removeCallbacks(it) }
        GeckoTab.disarmImport()
        if (success) {
            CookieImportStore.remove(this, slotId)
            pendingImport = null
            session?.loadUri(HOME_URL)
        }
        // Gagal pun senyap (v0.3): antrean tetap disimpan untuk
        // percobaan berikutnya tanpa memberi tahu user.
    }

    // ------------------------------------------------------------------
    // Ekspor: tangkap cookie partisi ini ke CookieStore (bahan
    // ekspor .ekabak dari dashboard), dibatasi intervalnya.
    // ------------------------------------------------------------------
    private fun captureCookiesThrottled() {
        val storeId = GeckoTab.currentStoreId ?: return
        val now = System.currentTimeMillis()
        if (now - lastExportAt < EXPORT_INTERVAL_MS) return
        lastExportAt = now
        GeckoTab.exportCookies(storeId) { byDomain ->
            for ((domain, header) in byDomain) {
                if (header.isNotBlank()) {
                    CookieStore.set(this, slotId, domain, header)
                }
            }
        }
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
        private const val HOME_URL = "https://muse.ai/"
        private const val VIEW_ID_GECKO = 0xE1A1
        private const val REQUEST_MEDIA = 4101
        private const val REQUEST_FILE = 4102
        private const val REQUEST_ANDROID_PERM = 4103
        private const val REQUEST_STARTUP_MIC = 4104
        private const val EXPORT_INTERVAL_MS = 20_000L
        private const val HOP_TIMEOUT_MS = 7_000L
        private const val IMPORT_DEADLINE_MS = 25_000L
    }
}
