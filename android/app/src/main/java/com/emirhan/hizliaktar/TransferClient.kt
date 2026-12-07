package com.emirhan.hizliaktar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.min

object TransferClient {
    fun send(ctx: Context, peer: Peer, items: List<SendItem>) {
        val tr = Hub.newTransfer(false, peer.name, items.sumOf { it.size }, items.size)
        tr.files.addAll(items.map { HistoryFile(it.name, it.size, it.uri.toString()) })
        tr.status = "Karşı tarafın onayı bekleniyor…"
        try {
            Socket().use { s ->
                s.sendBufferSize = 4 shl 20
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(peer.ip, peer.port), 6000)
                val out = BufferedOutputStream(s.getOutputStream(), Proto.BUF)
                val inp = BufferedInputStream(s.getInputStream())

                val files = JSONArray()
                items.forEach { files.put(JSONObject().put("n", it.name).put("s", it.size)) }
                val offer = JSONObject()
                    .put("t", "offer").put("id", Prefs.deviceId).put("name", Prefs.deviceName)
                    .put("os", "android").put("files", files)
                Prefs.pairedPc?.let { if (it.id == peer.id) offer.put("key", it.key) }
                Proto.write(out, offer)

                s.soTimeout = 130_000
                val r = Proto.read(inp)
                if (r.optString("t") != "accept") {
                    tr.finish(false, "Karşı taraf reddetti")
                    return
                }
                s.soTimeout = 60_000
                tr.status = null

                val buf = ByteArray(Proto.BUF)
                for (it in items) {
                    tr.current = it.name
                    Proto.write(out, JSONObject().put("t", "file").put("n", it.name).put("s", it.size))
                    val ins = ctx.contentResolver.openInputStream(it.uri) ?: throw IOException("Dosya açılamadı: ${it.name}")
                    ins.use { stream ->
                        var left = it.size
                        while (left > 0) {
                            val n = stream.read(buf, 0, min(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("Dosya okunamadı: ${it.name}")
                            out.write(buf, 0, n)
                            left -= n
                            tr.add(n)
                        }
                    }
                    tr.filesDone++
                }
                Proto.write(out, JSONObject().put("t", "end"))
                val d = Proto.read(inp)
                tr.finish(d.optString("t") == "done", null)
            }
        } catch (e: Exception) {
            tr.finish(false, e.message ?: "Bağlantı hatası")
        }
    }
}
