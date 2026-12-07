package com.masdien.musemulti

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

/**
 * Pemilik GeckoRuntime tunggal + jembatan ekstensi "Eka Bridge"
 * (versi TAB).
 *
 * Ekstensi bawaan (assets/eka-bridge) adalah satu-satunya jalur
 * memindahkan cookie masuk/keluar partisi contextId Gecko:
 * StorageController tidak menyediakan API baca/tulis cookie.
 * Komunikasi dua arah lewat port native "browser":
 *  - ekstensi -> aplikasi: {type:"store"} (store cookie sesi
 *    yang sedang terbuka ditemukan), {type:"import-done"},
 *    {type:"export-result"}.
 *  - aplikasi -> ekstensi: {type:"import"}, {type:"export"}.
 */
object GeckoTab {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var runtime: GeckoRuntime? = null
    private var port: WebExtension.Port? = null
    private var nextReqId = 1
    private val pending = mutableMapOf<Int, (JSONObject) -> Unit>()

    /** Store cookie partisi sesi yang terakhir dilaporkan hidup. */
    @Volatile
    var currentStoreId: String? = null
        private set

    /** Dipanggil (di main thread) tiap ekstensi melaporkan store
     * sesi yang terbuka. TabSessionActivity memasang ini. */
    var storeListener: ((storeId: String, url: String) -> Unit)? = null

    /** Dipanggil (di main thread) saat content script selesai
     * menanam cookie impor di satu domain (impor v0.2). */
    var domainDoneListener: ((domain: String) -> Unit)? = null

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val rt = GeckoRuntime.create(context.applicationContext)
        runtime = rt
        rt.webExtensionController
            .installBuiltIn("resource://android/assets/eka-bridge/")
            .accept(
                { ext ->
                    ext?.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(p: WebExtension.Port) {
                                port = p
                                p.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(
                                        message: Any,
                                        prt: WebExtension.Port,
                                    ) {
                                        val json = message as? JSONObject ?: return
                                        handleMessage(json)
                                    }

                                    override fun onDisconnect(prt: WebExtension.Port) {
                                        if (port === prt) port = null
                                    }
                                })
                            }
                        },
                        "browser",
                    )
                },
                { /* ekstensi gagal pasang: impor/ekspor nonaktif, sesi tetap jalan */ },
            )
        return rt
    }

    private fun handleMessage(json: JSONObject) {
        when (json.optString("type")) {
            "store" -> {
                val storeId = json.optString("storeId")
                if (storeId.isNotEmpty()) {
                    currentStoreId = storeId
                    val url = json.optString("url")
                    mainHandler.post { storeListener?.invoke(storeId, url) }
                }
            }
            "domain-done" -> {
                val domain = json.optString("domain")
                if (domain.isNotEmpty()) {
                    mainHandler.post { domainDoneListener?.invoke(domain) }
                }
            }
            "export-result" -> {
                val reqId = json.optInt("reqId")
                val callback = synchronized(pending) { pending.remove(reqId) }
                if (callback != null) {
                    mainHandler.post { callback(json) }
                }
            }
        }
    }

    private fun sendWithReply(
        message: JSONObject,
        onReply: (JSONObject) -> Unit,
    ): Boolean {
        val p = port ?: return false
        val reqId = synchronized(pending) {
            val id = nextReqId++
            pending[id] = onReply
            id
        }
        message.put("reqId", reqId)
        return try {
            p.postMessage(message)
            true
        } catch (_: Exception) {
            synchronized(pending) { pending.remove(reqId) }
            false
        }
    }

    /** Jembatan ekstensi sudah tersambung (port native hidup)? */
    fun isBridgeConnected(): Boolean = port != null

    /**
     * "Persenjatai" impor cookie (v0.2): ekstensi menyimpan
     * peta domain -> header ini, dan content script tiap domain
     * akan menanam cookie-nya sendiri saat halamannya dimuat di
     * sesi ini. Mengembalikan false bila jembatan belum
     * tersambung — pemanggil menjadwalkan percobaan ulang.
     */
    fun armImport(cookiesByDomain: Map<String, String>): Boolean {
        val p = port ?: return false
        val cookies = JSONObject()
        for ((domain, header) in cookiesByDomain) {
            cookies.put(domain, header)
        }
        val message = JSONObject()
        message.put("type", "arm-import")
        message.put("cookies", cookies)
        return try {
            p.postMessage(message)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Cabut persenjataan impor (selesai / dibatalkan). */
    fun disarmImport() {
        try {
            port?.postMessage(JSONObject().put("type", "disarm-import"))
        } catch (_: Exception) {
        }
    }

    /**
     * Baca cookie sesi ini (per domain, termasuk httpOnly) untuk
     * disimpan ke CookieStore — bahan ekspor .ekabak dari
     * dashboard. onResult menerima domain -> string header.
     */
    fun exportCookies(
        storeId: String,
        onResult: (Map<String, String>) -> Unit,
    ) {
        val message = JSONObject()
        message.put("type", "export")
        message.put("storeId", storeId)
        message.put("domains", JSONArray(CookieStore.DOMAINS))
        val sent = sendWithReply(message) { reply ->
            val cookies = reply.optJSONObject("cookies")
            val out = mutableMapOf<String, String>()
            if (cookies != null) {
                for (domain in CookieStore.DOMAINS) {
                    out[domain] = cookies.optString(domain, "")
                }
            }
            onResult(out)
        }
        if (!sent) onResult(emptyMap())
    }
}
