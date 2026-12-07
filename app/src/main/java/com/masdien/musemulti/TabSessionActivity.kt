package com.masdien.musemulti

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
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
import java.io.File

/**
 * Sesi akun di mesin Gecko (Firefox) — jantung Eka Corp Tab.
 *
 * Satu activity untuk semua akun; pemisah antar akun adalah
 * contextId GeckoSession (identitas kontekstual): cookie dan
 * storage tiap slot terpisah di dalam satu profil Gecko, dan
 * tetap tersimpan antar kunjungan.
 *
 * Cookie impor (.ekabak / tempel) diterapkan lewat ekstensi
 * Eka Bridge begitu store partisi sesi ini ditemukan; cookie
 * sesi ditangkap kembali ke CookieStore untuk ekspor, meniru
 * pola WebView di Eka Corp biasa.
 */
class TabSessionActivity : AppCompatActivity() {

    private lateinit var slotId: String
    private var session: GeckoSession? = null
    private var canGoBack = false

    /** Cookie impor yang menunggu diterapkan (domain -> header). */
    private var pendingImport: Map<String, String>? = null
    private var importApplied = false
    private var lastExportAt = 0L

    private data class PendingMedia(
        val audioSource: GeckoSession.PermissionDelegate.MediaSource?,
        val videoSource: GeckoSession.PermissionDelegate.MediaSource?,
        val callback: GeckoSession.PermissionDelegate.MediaCallback,
    )

    private var pendingMedia: PendingMedia? = null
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
                if (map.isNotEmpty()) pendingImport = map
            } catch (_: Exception) {
            }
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

        val settings = GeckoSessionSettings.Builder()
            .contextId(AccountRegistry.contextId(slotId))
            .useTrackingProtection(false)
            .build()
        val geckoSession = GeckoSession(settings)
        session = geckoSession
        installDelegates(geckoSession)
        geckoSession.open(runtime)
        geckoView.setSession(geckoSession)

        // Store partisi ditemukan ekstensi -> terapkan impor.
        GeckoTab.storeListener = { storeId, _ -> applyImportIfReady(storeId) }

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
        if (GeckoTab.storeListener != null) GeckoTab.storeListener = null
        session?.close()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Tata letak: bilah atas tipis (kembali, foto, nama, ganti
    // akun) + GeckoView memenuhi sisa layar.
    // ------------------------------------------------------------------
    private fun buildLayout(accountName: String, role: String): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121C1B"))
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
        val photoFile = File(File(filesDir, "account_photos"), "$slotId.jpg")
        val bitmap = if (photoFile.exists()) {
            BitmapFactory.decodeFile(photoFile.absolutePath)
        } else {
            null
        }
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
        return root
    }

    private fun showAccountSwitcher() {
        val accounts = AccountStore.load(this)
        if (accounts.isEmpty()) return
        val labels = accounts.map { (id, name) ->
            val r = AccountRoleStore.get(this, id)
            if (r.isNotEmpty()) "$name \u00b7 $r" else name
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Ganti akun")
            .setItems(labels) { _, which ->
                val chosen = accounts[which].first
                if (chosen != slotId) {
                    startActivity(
                        Intent(this, TabSessionActivity::class.java)
                            .putExtra(EXTRA_SLOT_ID, chosen),
                    )
                    finish()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Slot terakhir dibuka (untuk pintu masuk tanpa extra,
     * mis. dari notifikasi lama). */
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
                // Jalur cadangan penerapan impor (bila laporan
                // store dari ekstensi datang lebih dulu dari
                // listener terpasang).
                GeckoTab.currentStoreId?.let { applyImportIfReady(it) }
                captureCookiesThrottled()
            }
        }
        geckoSession.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                val videoSource = video?.firstOrNull {
                    it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
                } ?: video?.firstOrNull()
                val audioSource = audio?.firstOrNull()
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
                    callback.grant(audioSource, videoSource)
                } else {
                    pendingMedia = PendingMedia(audioSource, videoSource, callback)
                    requestPermissions(missing.toTypedArray(), REQUEST_MEDIA)
                }
            }
        }
        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFilePrompt = prompt to result
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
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
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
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
            pending.callback.grant(pending.audioSource, pending.videoSource)
        } else if (audioOk || videoOk) {
            pending.callback.grant(
                if (audioOk) pending.audioSource else null,
                if (videoOk) pending.videoSource else null,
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
            result.complete(prompt.confirm(this, uris.toTypedArray()))
        }
    }

    // ------------------------------------------------------------------
    // Impor / ekspor cookie lewat Eka Bridge
    // ------------------------------------------------------------------
    private fun applyImportIfReady(storeId: String) {
        val pending = pendingImport ?: return
        if (importApplied) return
        importApplied = true
        GeckoTab.importCookies(storeId, pending) { errors ->
            if (errors >= 0) {
                // Jembatan tersambung: antrean selesai, muat
                // ulang supaya sesi langsung terbaca login.
                CookieImportStore.remove(this, slotId)
                pendingImport = null
                session?.loadUri(HOME_URL)
            } else {
                // Jembatan belum tersambung: antrean dipertahan-
                // kan untuk pembukaan berikutnya.
                importApplied = false
            }
        }
    }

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
        private const val EXPORT_INTERVAL_MS = 20_000L
    }
}
