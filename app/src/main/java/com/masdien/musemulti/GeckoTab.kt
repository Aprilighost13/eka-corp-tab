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
            "import-done", "export-result" -> {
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

    /**
     * Terapkan cookie impor (format CookieStore: per domain satu
     * string header "a=1; b=2") ke store partisi sesi ini.
     * Cookie diberi masa berlaku +180 hari: string header tidak
     * membawa tanggal kedaluwarsa aslinya, dan cookie tanpa
     * tanggal akan dianggap cookie sesi oleh Gecko (hilang saat
     * runtime mati). onDone menerima jumlah cookie yang gagal
     * (-1 = jembatan tidak tersambung).
     */
    fun importCookies(
        storeId: String,
        cookiesByDomain: Map<String, String>,
        onDone: (errors: Int) -> Unit,
    ) {
        val expirySeconds =
            System.currentTimeMillis() / 1000 + 180L * 24 * 3600
        val array = JSONArray()
        for ((domain, header) in cookiesByDomain) {
            for (pair in header.split(";")) {
                val trimmed = pair.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) continue
                val obj = JSONObject()
                obj.put("url", "https://$domain/")
                obj.put("name", trimmed.substring(0, eq).trim())
                obj.put("value", trimmed.substring(eq + 1).trim())
                obj.put("expirationDate", expirySeconds)
                array.put(obj)
            }
        }
        if (array.length() == 0) {
            onDone(0)
            return
        }
        val message = JSONObject()
        message.put("type", "import")
        message.put("storeId", storeId)
        message.put("cookies", array)
        val sent = sendWithReply(message) { reply ->
            onDone(reply.optInt("errors", 0))
        }
        if (!sent) onDone(-1)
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
