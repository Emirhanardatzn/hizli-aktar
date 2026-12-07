package com.emirhan.hizliaktar

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.min

/** Gelen dosyaları dinler ve İndirilenler/HizliAktar klasörüne kaydeder. */
class TransferServer(private val ctx: Context) {
    @Volatile private var server: ServerSocket? = null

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
                val inp = BufferedInputStream(s.getInputStream(), Proto.BUF)
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val first = Proto.read(inp)
                when (first.optString("t")) {
                    "hello" -> Proto.write(out, Hub.helloJson())
                    "offer" -> receive(first, inp, out, s.inetAddress.hostAddress ?: "")
                }
            }
        } catch (e: Exception) {
            Log.w("HizliServer", "conn", e)
        }
    }

    private fun receive(offer: JSONObject, inp: InputStream, out: OutputStream, ip: String) {
        val senderId = offer.getString("id")
        val senderName = offer.optString("name", "Cihaz")
        val arr = offer.getJSONArray("files")
        val files = (0 until arr.length()).map {
            val f = arr.getJSONObject(it)
            f.getString("n") to f.getLong("s")
        }
        // Gönderen cihazı listeye ekle ki geri dosya atabilelim
        if (ip.isNotEmpty()) {
            Hub.discovery.upsert(
                Peer(senderId, senderName, offer.optString("os", "?"), ip, Proto.TCP_PORT, SystemClock.elapsedRealtime(), sticky = true)
            )
        }

        val ok = if (Prefs.isTrusted(senderId)) true else Hub.askAccept(IncomingOffer(senderId, senderName, files))
        if (!ok) {
            Proto.write(out, JSONObject().put("t", "reject"))
            return
        }
        Proto.write(out, JSONObject().put("t", "accept"))

        val tr = Hub.newTransfer(true, senderName, files.sumOf { it.second }, files.size)
        try {
            val buf = ByteArray(Proto.BUF)
            while (true) {
                val m = Proto.read(inp)
                when (m.optString("t")) {
                    "file" -> {
                        val name = Proto.safeName(m.getString("n"))
                        tr.current = name
                        val size = m.getLong("s")
                        val uri = saveFile(name, size, inp, buf, tr)
                        tr.files.add(HistoryFile(name, size, uri))
                        tr.filesDone++
                    }
                    "end" -> {
                        Proto.write(out, JSONObject().put("t", "done"))
                        tr.finish(true, null)
                        return
                    }
                    else -> throw IOException("Beklenmeyen mesaj")
                }
            }
        } catch (e: Exception) {
            tr.finish(false, e.message ?: "Bağlantı koptu")
        }
    }

    private fun saveFile(name: String, size: Long, inp: InputStream, buf: ByteArray, tr: Transfer): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HizliAktar")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Telefona kaydedilemedi")
        var ok = false
        try {
            val os = cr.openOutputStream(uri) ?: throw IOException("Dosya açılamadı")
            os.use {
                var left = size
                while (left > 0) {
                    val r = inp.read(buf, 0, min(buf.size.toLong(), left).toInt())
                    if (r < 0) throw EOFException("Bağlantı koptu")
                    it.write(buf, 0, r)
                    left -= r
                    tr.add(r)
                }
            }
            ok = true
        } finally {
            if (ok) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                cr.update(uri, done, null, null)
            } else {
                try { cr.delete(uri, null, null) } catch (_: Exception) {}
            }
        }
        return uri.toString()
    }
}
