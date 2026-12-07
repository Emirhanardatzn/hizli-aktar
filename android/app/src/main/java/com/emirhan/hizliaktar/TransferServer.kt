package com.emirhan.hizliaktar

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.min

/** Gelen dosyaları dinler; şifreli kanal, iptal ve kaldığı yerden devam destekli (bkz. PROTOCOL.md). */
class TransferServer(private val ctx: Context) {
    @Volatile private var server: ServerSocket? = null

    private class OfferFile(val path: String, val size: Long, val key: String)

    @Synchronized
    fun start() {
        if (server != null) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.receiveBufferSize = 4 shl 20
        ss.bind(InetSocketAddress(Proto.TCP_PORT))
        server = ss
        thread(isDaemon = true, name = "srv-accept") {
            while (!ss.isClosed) {
                try {
                    val c = ss.accept()
                    thread(isDaemon = true, name = "srv-conn") { handle(c) }
                } catch (_: Exception) {
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    private fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.tcpNoDelay = true
                s.soTimeout = 20_000
                val inp = BufferedInputStream(s.getInputStream(), Proto.BUF + (64 shl 10))
                val out = BufferedOutputStream(s.getOutputStream(), 64 shl 10)
                val first = Proto.read(inp)
                when (first.optString("t")) {
                    "hello" -> {
                        Proto.write(out, Hub.helloJson())
                        val id = first.optString("id")
                        val ip = s.inetAddress.hostAddress
                        if (id.isNotBlank() && id != Prefs.deviceId && ip != null && first.optInt("port") == Proto.TCP_PORT) {
                            Hub.discovery.upsert(Peer(id, first.optString("name", "Cihaz"), first.optString("os", "?"),
                                ip, Proto.TCP_PORT, SystemClock.elapsedRealtime()))
                        }
                    }
                    "key" -> session(s, first, inp, out)
                }
            }
        } catch (e: Exception) {
            Log.w("HizliServer", "conn", e)
        }
    }

    private fun session(s: Socket, k: JSONObject, inp: InputStream, out: OutputStream) {
        val cid = k.getString("id")
        val cname = k.optString("name", "Cihaz")
        s.inetAddress?.hostAddress?.let { ip ->
            Hub.discovery.upsert(Peer(cid, cname, k.optString("os", "?"), ip, Proto.TCP_PORT, SystemClock.elapsedRealtime()))
        }

        // Ortak sır: önce "bağ", sonra QR eşleşmesi, yoksa şifreli ama doğrulanmamış
        val want = k.optString("psk", "none")
        val bond = Prefs.bondFor(cid)
        val pc = Prefs.pairedPc
        val agreed = when {
            want == "bond" && bond != null -> "bond"
            want == "pair" && pc != null && pc.id == cid -> "pair"
            else -> "none"
        }
        val psk = when (agreed) {
            "bond" -> bond!!
            "pair" -> pc!!.key.toByteArray(Charsets.UTF_8)
            else -> ByteArray(0)
        }
        val kp = Crypto.newKeyPair()
        val nS = Crypto.random(16)
        Proto.write(
            out, JSONObject().put("t", "key").put("v", 2)
                .put("id", Prefs.deviceId).put("name", Prefs.deviceName).put("os", "android")
                .put("pub", Crypto.b64(kp.public.encoded)).put("n", Crypto.b64(nS)).put("psk", agreed)
        )
        val keys = Crypto.derive(kp, Crypto.unb64(k.getString("pub")), Crypto.unb64(k.getString("n")), nS, psk)
        val ch = SecureChannel(inp, out, txKey = keys.s2c, rxKey = keys.c2s)

        val offer = ch.recvJson()   // ortak sır uyuşmazsa burada düşer
        if (offer.optString("t") != "offer") return
        val arr = offer.optJSONArray("files") ?: JSONArray()
        val files = (0 until arr.length()).map {
            val f = arr.getJSONObject(it)
            OfferFile(f.getString("p"), f.getLong("s"), f.optString("k", ""))
        }
        val text = offer.optString("text", "").ifEmpty { null }
        val verified = agreed != "none"
        val offsets = files.map { resumeOffset(cid, it) }
        val keysSet = files.map { it.key }.toSet()

        var always = false
        val auto = (verified && Prefs.isTrusted(cid)) || (files.isNotEmpty() && Hub.wasRecentlyAccepted(cid, keysSet))
        val ok = if (auto) true else {
            val o = IncomingOffer(cid, cname, files.map { it.path.substringAfterLast('/') to it.size }, text, keys.code)
            val r = Hub.askAccept(o)
            always = o.always
            r
        }
        if (!ok) {
            ch.sendJson(JSONObject().put("t", "reject"))
            return
        }
        Hub.rememberAccepted(cid, keysSet)

        val acc = JSONObject().put("t", "accept").put("off", JSONArray(offsets))
        // "Hep kabul et" denince ya da doğrulanmış ilk oturumda bağ kur: sonraki aktarımlar sorusuz ve doğrulanmış olur
        if (always || (verified && bond == null) || (Prefs.isTrusted(cid) && bond == null)) {
            val nb = Crypto.random(32)
            Prefs.setBond(cid, nb)
            Prefs.trust(cid, cname)
            acc.put("bond", Crypto.b64(nb))
        }
        ch.sendJson(acc)

        if (text != null) Hub.onTextReceived(cname, text)

        val total = files.sumOf { it.size }
        val tr = Hub.newTransfer(true, cname, total, files.size)
        tr.text = text
        tr.code = keys.code
        tr.resetTo(offsets.sum())
        tr.cancelHook = {
            try { ch.sendJson(JSONObject().put("t", "cancel")) } catch (_: Exception) {}
            try { s.close() } catch (_: Exception) {}
        }
        var current: OfferFile? = null
        try {
            s.soTimeout = 60_000
            while (true) {
                val m = ch.recvJson()
                when (m.optString("t")) {
                    "file" -> {
                        val i = m.getInt("i")
                        val f = files[i]
                        current = f
                        val segs = safeSegments(f.path)
                        tr.current = segs.last()
                        val uri = receiveFile(cid, f, segs, offsets[i], ch, tr)
                        tr.files.add(HistoryFile(segs.joinToString("/"), f.size, uri))
                        tr.filesDone++
                        current = null
                    }
                    "end" -> {
                        ch.sendJson(JSONObject().put("t", "done"))
                        tr.finish(true, null)
                        return
                    }
                    "cancel" -> {
                        current?.let { dropPartial(cid, it) }
                        tr.finish(false, "Gönderen iptal etti")
                        return
                    }
                    else -> throw IOException("Beklenmeyen mesaj")
                }
            }
        } catch (e: Exception) {
            if (tr.cancelRequested) {
                current?.let { dropPartial(cid, it) }
                tr.finish(false, "İptal edildi")
            } else {
                tr.finish(false, "Bağlantı koptu. Gönderen tekrar denerse kaldığı yerden devam eder.")
            }
        }
    }

    // ───────────── Kaldığı yerden devam ─────────────

    private fun partialKey(cid: String, f: OfferFile) = "$cid|${f.key}"

    private fun resumeOffset(cid: String, f: OfferFile): Long {
        if (f.key.isEmpty()) return 0
        val u = Prefs.partial(partialKey(cid, f)) ?: return 0
        return try {
            ctx.contentResolver.openFileDescriptor(Uri.parse(u), "r")?.use { min(it.statSize, f.size) } ?: 0
        } catch (e: Exception) {
            Prefs.setPartial(partialKey(cid, f), null)
            0
        }
    }

    private fun dropPartial(cid: String, f: OfferFile) {
        val key = partialKey(cid, f)
        Prefs.partial(key)?.let { u -> try { ctx.contentResolver.delete(Uri.parse(u), null, null) } catch (_: Exception) {} }
        Prefs.setPartial(key, null)
    }

    private fun receiveFile(cid: String, f: OfferFile, segs: List<String>, offset: Long, ch: SecureChannel, tr: Transfer): String {
        val cr = ctx.contentResolver
        val key = partialKey(cid, f)
        var uri = if (offset > 0) Prefs.partial(key)?.let { Uri.parse(it) } else null
        val start = if (uri != null) offset else 0L
        if (uri == null) {
            val name = segs.last()
            val dirs = segs.dropLast(1)
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    (listOf(Environment.DIRECTORY_DOWNLOADS, "HizliAktar") + dirs).joinToString("/")
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Telefona kaydedilemedi")
            if (f.key.isNotEmpty()) Prefs.setPartial(key, uri.toString())
        }
        if (start == 0L && offset > 0) tr.resetTo(tr.doneBytes - offset)
        val pfd = cr.openFileDescriptor(uri, "rw") ?: throw IOException("Dosya açılamadı")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { fos ->
                val chan = fos.channel
                chan.position(start)
                var left = f.size - start
                while (left > 0) {
                    val fr = ch.recv()
                    if (fr.type == SecureChannel.J) {
                        if (fr.json().optString("t") == "cancel") throw IOException("Gönderen iptal etti")
                        throw IOException("Beklenmeyen mesaj")
                    }
                    val n = min(fr.len.toLong(), left).toInt()
                    fos.write(fr.buf, fr.off, n)
                    left -= n
                    tr.add(n)
                }
                chan.truncate(f.size)
            }
        }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        cr.update(uri, done, null, null)
        Prefs.setPartial(key, null)
        return uri.toString()
    }
}
