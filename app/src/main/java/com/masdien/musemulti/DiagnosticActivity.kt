package com.masdien.musemulti

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Tes diagnostik audio & panggilan (v0.7).
 *
 * Latar: di Eka Corp Tab, mikrofon terambil (indikator mic
 * menyala) tapi Call dan dikte muse.ai tetap gagal, sementara
 * di aplikasi Firefox tablet yang sama semuanya lancar.
 * Halaman uji lokal ini memeriksa satu per satu kemampuan yang
 * dipakai fitur-fitur itu — getUserMedia, aliran audio asli,
 * MediaRecorder, WebRTC, SpeechRecognition — di dalam sesi
 * Gecko aplikasi ini sendiri, lalu hasilnya ditampilkan apa
 * adanya supaya bisa di-screenshot / disalin ke Tari.
 *
 * Halaman disajikan server HTTP kecil di 127.0.0.1 (konteks
 * aman untuk getUserMedia) dan hasilnya dikirim balik lewat
 * POST ke server yang sama. Tanpa ekstensi, tanpa server luar.
 */
class DiagnosticActivity : AppCompatActivity() {

    private var server: DiagServer? = null
    private var session: GeckoSession? = null
    private lateinit var statusView: TextView
    private lateinit var resultView: TextView
    private lateinit var resultScroll: ScrollView
    private lateinit var geckoView: GeckoView
    private var rawResult: String = ""

    private data class PendingMedia(
        val audioSource: GeckoSession.PermissionDelegate.MediaSource?,
        val videoSource: GeckoSession.PermissionDelegate.MediaSource?,
        val callback: GeckoSession.PermissionDelegate.MediaCallback,
    )

    private var pendingMedia: PendingMedia? = null
    private var pendingAndroidPerm:
        GeckoSession.PermissionDelegate.Callback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())

        val srv = DiagServer(TEST_PAGE) { body ->
            Handler(Looper.getMainLooper()).post { showResult(body) }
        }
        server = srv
        srv.start()
        val port = srv.port
        if (port <= 0) {
            statusView.text = "Server uji gagal start — tutup dan coba lagi."
            return
        }

        val runtime = try {
            GeckoTab.runtime(this)
        } catch (_: Exception) {
            statusView.text = "Mesin Firefox gagal dimuat."
            return
        }
        val settings = GeckoSessionSettings.Builder()
            .useTrackingProtection(false)
            .build()
        val geckoSession = GeckoSession(settings)
        session = geckoSession
        installPermissionDelegate(geckoSession)
        geckoSession.open(runtime)
        geckoView.setSession(geckoSession)
        statusView.text =
            "Tes berjalan… saat diminta, izinkan mikrofon dan " +
            "bersuaralah beberapa detik."
        geckoSession.loadUri("http://127.0.0.1:$port/")
    }

    override fun onDestroy() {
        session?.close()
        session = null
        server?.stop()
        server = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildLayout(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121C1B"))
            val sbRes = resources.getIdentifier(
                "status_bar_height", "dimen", "android",
            )
            val sb = if (sbRes > 0) resources.getDimensionPixelSize(sbRes) else 0
            setPadding(0, sb, 0, 0)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        bar.addView(TextView(this).apply {
            text = "‹"
            textSize = 26f
            setTextColor(Color.parseColor("#63E08F"))
            setPadding(dp(8), 0, dp(10), 0)
            setOnClickListener { finish() }
        })
        bar.addView(TextView(this).apply {
            text = "Tes Diagnostik"
            textSize = 15f
            setTextColor(Color.parseColor("#E8F2EA"))
        })
        root.addView(bar)
        statusView = TextView(this).apply {
            text = "Menyiapkan tes…"
            textSize = 13f
            setTextColor(Color.parseColor("#E08A3B"))
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        root.addView(statusView)
        geckoView = GeckoView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        }
        root.addView(geckoView)
        resultView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#E8F2EA"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextIsSelectable(true)
        }
        resultScroll = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            addView(resultView)
        }
        root.addView(resultScroll)
        val copyBtn = Button(this).apply {
            text = "Salin hasil tes"
            setOnClickListener {
                if (rawResult.isBlank()) {
                    Toast.makeText(
                        this@DiagnosticActivity,
                        "Hasil belum ada — tunggu tes selesai",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setOnClickListener
                }
                val cm = getSystemService(CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("diagnostik", rawResult))
                Toast.makeText(
                    this@DiagnosticActivity,
                    "Hasil tersalin — tempel ke chat Tari",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        root.addView(copyBtn)
        return root
    }

    private fun showResult(body: String) {
        rawResult = body
        val sb = StringBuilder()
        try {
            val obj = JSONObject(body)
            sb.append("Mesin: ").append(obj.optString("ua")).append("\n\n")
            val tests = obj.optJSONArray("tests")
            if (tests != null) {
                for (i in 0 until tests.length()) {
                    val t = tests.optJSONObject(i) ?: continue
                    sb.append(if (t.optBoolean("ok")) "✓ " else "✗ ")
                        .append(t.optString("name"))
                    val detail = t.optString("detail")
                    if (detail.isNotBlank()) {
                        sb.append("\n   ").append(detail)
                    }
                    sb.append("\n")
                }
            }
        } catch (_: Exception) {
            sb.append(body)
        }
        resultView.text = sb.toString()
        statusView.text = "Tes selesai. Screenshot layar ini, atau " +
            "tekan Salin hasil tes lalu tempel ke Tari."
        geckoView.visibility = View.GONE
        resultScroll.visibility = View.VISIBLE
    }

    // Izin media: logika yang sama persis dengan TabSessionActivity
    // (delegate yang sama, urutan grant (video, audio) yang sama),
    // supaya tes ini mengukur lingkungan yang sesungguhnya.
    private fun installPermissionDelegate(geckoSession: GeckoSession) {
        geckoSession.permissionDelegate = TabPermissionDelegate(
            object : TabPermissionDelegate.Host {
                override fun onAndroidPermissions(
                    permissions: Array<String>,
                    callback: GeckoSession.PermissionDelegate.Callback,
                ) {
                    val missing = permissions.filter {
                        ContextCompat.checkSelfPermission(
                            this@DiagnosticActivity, it,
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
                    requestPermissions(missing.toTypedArray(), REQUEST_ANDROID_PERM)
                }

                override fun onMediaSources(
                    audioSource: GeckoSession.PermissionDelegate.MediaSource?,
                    videoSource: GeckoSession.PermissionDelegate.MediaSource?,
                    callback: GeckoSession.PermissionDelegate.MediaCallback,
                ) {
                    val missing = mutableListOf<String>()
                    if (audioSource != null &&
                        ContextCompat.checkSelfPermission(
                            this@DiagnosticActivity,
                            Manifest.permission.RECORD_AUDIO,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        missing += Manifest.permission.RECORD_AUDIO
                    }
                    if (videoSource != null &&
                        ContextCompat.checkSelfPermission(
                            this@DiagnosticActivity,
                            Manifest.permission.CAMERA,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        missing += Manifest.permission.CAMERA
                    }
                    if (missing.isEmpty()) {
                        callback.grant(videoSource, audioSource)
                    } else {
                        pendingMedia = PendingMedia(audioSource, videoSource, callback)
                        requestPermissions(missing.toTypedArray(), REQUEST_MEDIA)
                    }
                }
            },
        )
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

    companion object {
        private const val REQUEST_MEDIA = 5101
        private const val REQUEST_ANDROID_PERM = 5103

        // Halaman uji. Hindari template literal & tanda $ di JS
        // (string mentah Kotlin) — semua konkatenasi biasa.
        private const val TEST_PAGE = """<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Diag</title>
<style>body{background:#121C1B;color:#E8F2EA;font-family:sans-serif;padding:16px}</style>
</head><body>
<h3>Tes berjalan…</h3>
<p>Izinkan mikrofon bila diminta, lalu <b>bersuaralah beberapa detik</b> (tes mengukur suara asli dari mikrofon).</p>
<pre id="out">menyiapkan…</pre>
<script>
var R = {ua: navigator.userAgent, tests: []};
function log(name, ok, detail){ R.tests.push({name:name, ok:!!ok, detail:String(detail||'')}); var el=document.getElementById('out'); el.textContent += '\n' + (ok?'OK  ':'GAGAL ') + name; }
function timeoutP(p, ms, label){ return Promise.race([p, new Promise(function(_,rej){ setTimeout(function(){ rej(new Error('timeout '+label)); }, ms); })]); }
function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
async function run(){
  log('mediaDevices tersedia', !!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia), 'origin='+location.origin);
  log('SpeechRecognition ada', !!window.SpeechRecognition, '');
  log('webkitSpeechRecognition ada', !!window.webkitSpeechRecognition, '');
  var stream = null;
  try {
    stream = await timeoutP(navigator.mediaDevices.getUserMedia({audio:true}), 10000, 'gum');
    var tracks = stream.getAudioTracks();
    log('getUserMedia audio', tracks.length > 0, tracks.length ? (tracks[0].label + ' | state=' + tracks[0].readyState + ' muted=' + tracks[0].muted) : 'tanpa track');
  } catch(e){ log('getUserMedia audio', false, e.name + ': ' + e.message); }
  if (stream) {
    try {
      var AC = window.AudioContext || window.webkitAudioContext;
      var ctx = new AC();
      var src = ctx.createMediaStreamSource(stream);
      var an = ctx.createAnalyser(); an.fftSize = 512; src.connect(an);
      var buf = new Uint8Array(an.frequencyBinCount); var peak = 0;
      var t0 = Date.now();
      while (Date.now() - t0 < 2500) { an.getByteTimeDomainData(buf); for (var i = 0; i < buf.length; i++) { var v = Math.abs(buf[i] - 128); if (v > peak) peak = v; } await sleep(50); }
      log('Audio mikrofon benar-benar mengalir', peak > 3, 'puncak=' + peak + ' (skala 0-127), ctx=' + ctx.state + ', rate=' + ctx.sampleRate);
      ctx.close();
    } catch(e){ log('Audio mikrofon benar-benar mengalir', false, e.name + ': ' + e.message); }
  }
  try {
    var mimes = ['audio/webm;codecs=opus','audio/webm','audio/mp4','audio/ogg;codecs=opus','audio/ogg'];
    var sup = mimes.map(function(m){ return m + '=' + (window.MediaRecorder ? MediaRecorder.isTypeSupported(m) : 'n/a'); }).join(' ; ');
    log('MediaRecorder tersedia', !!window.MediaRecorder, sup);
    if (stream && window.MediaRecorder) {
      var mime = '';
      for (var j = 0; j < mimes.length; j++) { if (MediaRecorder.isTypeSupported(mimes[j])) { mime = mimes[j]; break; } }
      var rec = new MediaRecorder(stream, mime ? {mimeType: mime} : undefined);
      var sizes = [];
      rec.ondataavailable = function(ev){ if (ev.data && ev.data.size) sizes.push(ev.data.size); };
      var doneP = new Promise(function(res){ rec.onstop = res; });
      rec.start(200); await sleep(1200); rec.stop(); await timeoutP(doneP, 4000, 'recstop');
      var total = sizes.reduce(function(a,b){ return a + b; }, 0);
      log('MediaRecorder merekam', total > 0, 'mime=' + (mime || 'default') + ' bytes=' + total);
    }
  } catch(e){ log('MediaRecorder merekam', false, e.name + ': ' + e.message); }
  try {
    var pc1 = new RTCPeerConnection(), pc2 = new RTCPeerConnection();
    pc1.onicecandidate = function(e){ if (e.candidate) pc2.addIceCandidate(e.candidate).catch(function(){}); };
    pc2.onicecandidate = function(e){ if (e.candidate) pc1.addIceCandidate(e.candidate).catch(function(){}); };
    pc1.createDataChannel('diag');
    if (stream) stream.getAudioTracks().forEach(function(tr){ pc1.addTrack(tr, stream); });
    var offer = await pc1.createOffer();
    await pc1.setLocalDescription(offer);
    await pc2.setRemoteDescription(pc1.localDescription);
    var ans = await pc2.createAnswer();
    await pc2.setLocalDescription(ans);
    await pc1.setRemoteDescription(pc2.localDescription);
    var okConn = await new Promise(function(res){
      var to = setTimeout(function(){ res(false); }, 9000);
      function chk(){ if (pc1.connectionState === 'connected' || pc1.connectionState === 'completed') { clearTimeout(to); res(true); } else if (pc1.connectionState === 'failed' || pc1.connectionState === 'closed') { clearTimeout(to); res(false); } }
      pc1.onconnectionstatechange = chk; chk();
    });
    log('WebRTC tersambung (loopback)', okConn, 'state=' + pc1.connectionState + ' ice=' + pc1.iceConnectionState);
    pc1.close(); pc2.close();
  } catch(e){ log('WebRTC tersambung (loopback)', false, e.name + ': ' + e.message); }
  if (stream) stream.getTracks().forEach(function(t){ t.stop(); });
  try { await fetch('/result', {method:'POST', headers:{'Content-Type':'application/json'}, body: JSON.stringify(R)}); } catch(e){}
  document.getElementById('out').textContent += '\nSELESAI — kembali ke aplikasi.';
}
window.addEventListener('load', function(){ setTimeout(run, 300); });
</script>
</body></html>"""
    }
}

/** Server HTTP mungil di 127.0.0.1 untuk halaman uji + hasil. */
private class DiagServer(
    private val page: String,
    private val onResult: (String) -> Unit,
) {
    @Volatile
    var port: Int = 0
        private set

    @Volatile
    private var running = false
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread {
            try {
                val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
                socket = ss
                port = ss.localPort
                while (running) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    try {
                        handle(client)
                    } catch (_: Exception) {
                    } finally {
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
        // Tunggu port siap (maks ~1 detik).
        var waited = 0
        while (port <= 0 && waited < 1000) {
            Thread.sleep(20)
            waited += 20
        }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun handle(client: java.net.Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
        val requestLine = reader.readLine() ?: return
        var contentLength = 0
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim()
                    .equals("Content-Length", ignoreCase = true)
            ) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }
        val parts = requestLine.split(" ")
        val method = parts.getOrNull(0) ?: ""
        val path = parts.getOrNull(1) ?: "/"
        val out = client.getOutputStream()
        if (method == "POST" && path.startsWith("/result")) {
            val buf = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(buf, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val body = String(buf, 0, read)
            respond(out, 200, "text/plain", "ok")
            onResult(body)
        } else if (method == "GET" && (path == "/" || path.startsWith("/?"))) {
            respond(out, 200, "text/html; charset=utf-8", page)
        } else {
            respond(out, 404, "text/plain", "not found")
        }
        out.flush()
    }

    private fun respond(
        out: java.io.OutputStream,
        code: Int,
        type: String,
        body: String,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\nContent-Type: $type\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
    }
}
