package com.emirhan.hizliaktar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Uygulaması olmayan biriyle (iPhone dahil) paylaşım: telefon küçük bir web sunucusu açar,
 * karşı taraf QR'ı okutup dosyaları tarayıcıdan indirir. İnternet kullanılmaz.
 */
object ShareServer {
    const val PORT = 47102

    data class Hotspot(val ssid: String, val pass: String) {
        fun wifiQr(): String {
            fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
            return "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
        }
    }

    data class State(val url: String?, val files: Int, val downloads: Int, val hotspot: Hotspot?, val error: String? = null)

    val state = MutableStateFlow<State?>(null)

    private var server: ServerSocket? = null
    private var items: List<SendItem> = emptyList()
    private var token = ""
    private val downloads = AtomicInteger(0)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var hotspot: Hotspot? = null
    private lateinit var app: Context

    @Synchronized
    fun start(ctx: Context, list: List<SendItem>) {
        app = ctx.applicationContext
        stopServer()
        items = list
        token = randomToken()
        downloads.set(0)
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(PORT))
            server = ss
            thread(isDaemon = true, name = "share-accept") {
                while (!ss.isClosed) {
                    try {
                        val c = ss.accept()
                        thread(isDaemon = true, name = "share-conn") { handle(c) }
                    } catch (_: Exception) {
                    }
                }
            }
            publish()
            Hub.refresh()
        } catch (e: Exception) {
            state.value = State(null, items.size, 0, hotspot, "Paylaşım başlatılamadı: ${e.message}")
        }
    }

    private fun publish(error: String? = null) {
        val ip = localIp()
        state.value = State(
            url = if (ip != null && server != null) "http://$ip:$PORT/$token" else null,
            files = items.size,
            downloads = downloads.get(),
            hotspot = hotspot,
            error = error ?: if (ip == null) "Wi-Fi'a bağlı değilsin. Aynı Wi-Fi'da değilseniz aşağıdan ağ aç." else null,
        )
    }

    @Synchronized
    fun stop() {
        val was = state.value != null
        stopServer()
        stopHotspot()
        state.value = null
        if (was) Hub.refresh()
    }

    private fun stopServer() {
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    // ───────────── Telefonun kendi küçük ağı (aynı Wi-Fi'da değilken) ─────────────

    @SuppressLint("MissingPermission")
    fun startHotspot(ctx: Context) {
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java) ?: return
        val main = Handler(Looper.getMainLooper())
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val (ssid, pass) = if (Build.VERSION.SDK_INT >= 30) {
                        val c = r.softApConfiguration
                        @Suppress("DEPRECATION")
                        (c.ssid ?: "") to (c.passphrase ?: "")
                    } else {
                        @Suppress("DEPRECATION")
                        val c = r.wifiConfiguration
                        @Suppress("DEPRECATION")
                        (c?.SSID ?: "") to (c?.preSharedKey ?: "")
                    }
                    hotspot = Hotspot(ssid.trim('"'), pass.trim('"'))
                    publish()
                    main.postDelayed({ publish() }, 1500)
                }

                override fun onFailed(reason: Int) {
                    publish("Ağ açılamadı (kod $reason). Konum açık mı, telefonun hotspot'u kapalı mı?")
                }
            }, main)
        } catch (e: SecurityException) {
            publish("Ağ açmak için izin gerekiyor")
        } catch (e: Exception) {
            publish("Ağ açılamadı: ${e.message}")
        }
    }

    fun stopHotspot() {
        try { reservation?.close() } catch (_: Exception) {}
        reservation = null
        hotspot = null
    }

    private fun localIp(): String? {
        var staIf: String? = null
        try {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm?.allNetworks?.forEach { n ->
                if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    cm.getLinkProperties(n)?.interfaceName?.let { staIf = it }
                }
            }
        } catch (_: Exception) {
        }
        val addrs = mutableListOf<Pair<String, String>>()
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name ?: continue
                if (name.startsWith("rmnet") || name.startsWith("tun") || name.startsWith("ccmni") || name.startsWith("dummy")) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && a.isSiteLocalAddress) addrs.add(name to (a.hostAddress ?: continue))
                }
            }
        } catch (_: Exception) {
        }
        if (hotspot != null) {
            addrs.firstOrNull { it.first != staIf && !it.first.startsWith("p2p") }?.let { return it.second }
        }
        addrs.firstOrNull { it.first == staIf }?.let { return it.second }
        return addrs.firstOrNull { it.first.startsWith("wlan") }?.second ?: addrs.firstOrNull()?.second
    }

    private fun randomToken(): String {
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..10).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    // ───────────── HTTP ─────────────

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.soTimeout = 15_000
                val inp = BufferedInputStream(s.getInputStream())
                val req = readLine(inp) ?: return
                while (true) {
                    val h = readLine(inp) ?: break
                    if (h.isEmpty()) break
                }
                s.soTimeout = 0
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val parts = req.split(" ")
                if (parts.size < 2 || (parts[0] != "GET" && parts[0] != "HEAD")) {
                    text(out, 405, "Desteklenmiyor")
                    return
                }
                val segs = parts[1].substringBefore('?').trim('/').split('/')
                if (segs.isEmpty() || segs[0] != token || server == null) {
                    html(out, 404, expiredPage())
                    return
                }
                when {
                    segs.size == 1 -> html(out, 200, page())
                    segs.size == 3 && segs[1] == "f" -> file(out, segs[2].toIntOrNull() ?: -1)
                    segs.size == 3 && segs[1] == "t" -> thumb(out, segs[2].toIntOrNull() ?: -1)
                    segs.size == 2 && segs[1] == "zip" -> zip(out)
                    else -> html(out, 404, expiredPage())
                }
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun head(out: OutputStream, code: Int, type: String, len: Long?, extra: String = "") {
        val status = when (code) { 200 -> "OK"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; else -> "Error" }
        val sb = StringBuilder("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nConnection: close\r\nCache-Control: no-store\r\n")
        if (len != null) sb.append("Content-Length: $len\r\n")
        sb.append(extra)
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun text(out: OutputStream, code: Int, msg: String) {
        val b = msg.toByteArray(Charsets.UTF_8)
        head(out, code, "text/plain; charset=utf-8", b.size.toLong())
        out.write(b)
    }

    private fun html(out: OutputStream, code: Int, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        head(out, code, "text/html; charset=utf-8", b.size.toLong())
        out.write(b)
    }

    private fun disposition(name: String): String {
        val ascii = name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
        val enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return "Content-Disposition: attachment; filename=\"$ascii\"; filename*=UTF-8''$enc\r\n"
    }

    private fun mimeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    private fun file(out: OutputStream, i: Int) {
        val it = items.getOrNull(i) ?: return text(out, 404, "Dosya yok")
        val ins = app.contentResolver.openInputStream(it.uri) ?: return text(out, 404, "Dosya açılamadı")
        downloads.incrementAndGet()
        publish()
        ins.use { stream ->
            head(out, 200, mimeOf(it.name), it.size, disposition(it.name))
            val buf = ByteArray(Proto.BUF)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
    }

    private fun thumb(out: OutputStream, i: Int) {
        val it = items.getOrNull(i) ?: return text(out, 404, "")
        val bmp = try {
            app.contentResolver.loadThumbnail(it.uri, Size(240, 240), null)
        } catch (e: Exception) {
            return text(out, 404, "")
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
        head(out, 200, "image/jpeg", bos.size().toLong())
        out.write(bos.toByteArray())
    }

    private fun zip(out: OutputStream) {
        downloads.incrementAndGet()
        publish()
        head(out, 200, "application/zip", null, disposition("HizliAktar.zip"))
        val used = HashSet<String>()
        ZipOutputStream(out).use { z ->
            z.setLevel(Deflater.NO_COMPRESSION)
            val buf = ByteArray(Proto.BUF)
            for (it in items) {
                var name = Proto.safeName(it.name)
                var k = 1
                while (!used.add(name)) {
                    val base = it.name.substringBeforeLast('.')
                    val ext = it.name.substringAfterLast('.', "")
                    name = "$base (${k++})" + if (ext.isNotEmpty()) ".$ext" else ""
                }
                z.putNextEntry(ZipEntry(name))
                app.contentResolver.openInputStream(it.uri)?.use { s ->
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        z.write(buf, 0, n)
                    }
                }
                z.closeEntry()
            }
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun isVisual(name: String): Boolean {
        val m = mimeOf(name)
        return m.startsWith("image/") || m.startsWith("video/")
    }

    private val css = """
        :root{--bg:#E7EDF0;--surface:#FFFFFF;--ink:#15232D;--slate:#5B6B76;--lake:#0B6F8F;--edge:rgba(21,35,45,.10)}
        @media (prefers-color-scheme:dark){:root{--bg:#0F1920;--surface:#16232B;--ink:#E7EEF1;--slate:#93A4AE;--lake:#4CB7D4;--edge:rgba(255,255,255,.10)}}
        *{box-sizing:border-box;margin:0;padding:0}
        body{font:16px/1.45 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;background:var(--bg);color:var(--ink);padding:28px 18px 40px}
        main{max-width:560px;margin:0 auto}
        .mark{width:44px;height:44px;border-radius:14px;background:var(--lake);display:grid;place-items:center;margin-bottom:18px}
        h1{font-size:26px;line-height:1.2;font-weight:650;letter-spacing:-.3px}
        p.lead{color:var(--slate);margin:6px 0 22px}
        ul{list-style:none;background:var(--surface);border:1px solid var(--edge);border-radius:20px;overflow:hidden}
        li{display:flex;align-items:center;gap:14px;padding:12px 14px}
        li+li{border-top:1px solid var(--edge)}
        .th{width:52px;height:52px;border-radius:12px;background:var(--bg);flex:none;object-fit:cover;display:grid;place-items:center;color:var(--slate)}
        .nm{flex:1;min-width:0}
        .nm b{display:block;font-weight:560;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
        .nm span{color:var(--slate);font-size:14px}
        a.dl{flex:none;text-decoration:none;color:var(--lake);font-weight:600;padding:8px 14px;border-radius:12px;border:1px solid var(--edge)}
        a.all{display:block;text-align:center;text-decoration:none;background:var(--lake);color:#fff;font-weight:600;padding:15px;border-radius:16px;margin-top:16px}
        footer{color:var(--slate);font-size:13px;margin-top:22px}
    """.trimIndent()

    private val markSvg = """<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 19.5V5M4.5 8.5 8 5l3.5 3.5M16 4.5V19m-3.5-3.5L16 19l3.5-3.5"/></svg>"""
    private val fileSvg = """<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M7 3.5h6.5L18 8v11.5a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-15a1 1 0 0 1 1-1z"/><path d="M13.5 3.5V8H18"/></svg>"""

    private fun page(): String {
        val sender = esc(Prefs.deviceName)
        val total = items.sumOf { it.size }
        val rows = items.mapIndexed { i, it ->
            val th = if (isVisual(it.name)) """<img class="th" src="/$token/t/$i" alt="" loading="lazy">"""
            else """<div class="th">$fileSvg</div>"""
            """<li>$th<div class="nm"><b>${esc(it.name)}</b><span>${fmtSize(it.size)}</span></div><a class="dl" href="/$token/f/$i">İndir</a></li>"""
        }.joinToString("")
        val all = if (items.size > 1) """<a class="all" href="/$token/zip">Hepsini indir (${fmtSize(total)})</a>""" else ""
        return """<!DOCTYPE html><html lang="tr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$sender seninle dosya paylaştı</title><style>$css</style></head><body><main>
            <div class="mark">$markSvg</div>
            <h1>$sender seninle ${items.size} dosya paylaştı</h1>
            <p class="lead">Dosyalar doğrudan telefondan geliyor, internete yüklenmiyor.</p>
            <ul>$rows</ul>$all
            <footer>HızlıAktar ile gönderildi. Paylaşım, gönderen kapatınca sona erer.</footer>
            </main></body></html>""".trimIndent()
    }

    private fun expiredPage(): String =
        """<!DOCTYPE html><html lang="tr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>Paylaşım bitti</title><style>$css</style></head><body><main>
            <div class="mark">$markSvg</div><h1>Bu paylaşım bitti</h1>
            <p class="lead">Gönderen paylaşımı kapatmış. Dosyalar lazımsa yeni bir QR kod istemen gerekiyor.</p>
            </main></body></html>""".trimIndent()
}
