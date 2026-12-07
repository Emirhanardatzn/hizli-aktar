package com.emirhan.hizliaktar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Gönderen taraf: şifreli kanal, iptal, kopunca 3 kez kaldığı yerden yeniden deneme. */
object TransferClient {
    private enum class Result { DONE, REJECTED, CANCELLED, REMOTE_CANCEL, FAILED }

    private class Cancelled : Exception()

    fun send(ctx: Context, peer0: Peer, items: List<SendItem>, text: String?) {
        val tr = Hub.newTransfer(false, peer0.name, items.sumOf { it.size }, items.size)
        tr.text = text
        tr.files.addAll(items.map { HistoryFile(it.name, it.size, it.uri.toString()) })
        var attempt = 0
        var lastError = "Bağlantı kurulamadı"
        while (true) {
            val peer = Hub.discovery.peers.value[peer0.id] ?: peer0
            val res = try {
                once(ctx, peer, items, text, tr)
            } catch (e: Cancelled) {
                Result.CANCELLED
            } catch (e: Exception) {
                lastError = e.message ?: "Bağlantı koptu"
                if (tr.cancelRequested) Result.CANCELLED else Result.FAILED
            }
            when (res) {
                Result.DONE -> { tr.finish(true, null); return }
                Result.REJECTED -> { tr.finish(false, "Karşı taraf reddetti"); return }
                Result.CANCELLED -> { tr.finish(false, "İptal edildi"); return }
                Result.REMOTE_CANCEL -> { tr.finish(false, "Karşı taraf durdurdu"); return }
                Result.FAILED -> {
                    if (attempt >= 3 || tr.cancelRequested) {
                        tr.finish(false, lastError)
                        return
                    }
                    attempt++
                    tr.status = "Bağlantı koptu, kaldığı yerden yeniden deneniyor ($attempt/3)…"
                    Thread.sleep(2000)
                    if (tr.cancelRequested) { tr.finish(false, "İptal edildi"); return }
                }
            }
        }
    }

    private fun resumeKey(it: SendItem): String =
        Crypto.sha256("${Prefs.deviceId}|${it.uri}|${it.name}|${it.size}".toByteArray())
            .take(8).joinToString("") { b -> "%02x".format(b) }

    private fun open(ctx: Context, item: SendItem, offset: Long): InputStream {
        if (offset > 0) {
            try {
                val pfd = ctx.contentResolver.openFileDescriptor(item.uri, "r")
                if (pfd != null) {
                    val fis = object : FileInputStream(pfd.fileDescriptor) {
                        override fun close() {
                            super.close()
                            pfd.close()
                        }
                    }
                    fis.channel.position(offset)
                    return fis
                }
            } catch (_: Exception) {
            }
        }
        val ins = ctx.contentResolver.openInputStream(item.uri) ?: throw IOException("Dosya açılamadı: ${item.name}")
        var skip = offset
        while (skip > 0) {
            val n = ins.skip(skip)
            if (n <= 0) throw IOException("Dosya okunamadı: ${item.name}")
            skip -= n
        }
        return ins
    }

    private fun once(ctx: Context, peer: Peer, items: List<SendItem>, text: String?, tr: Transfer): Result {
        Socket().use { s ->
            s.sendBufferSize = 4 shl 20
            s.tcpNoDelay = true
            var ch: SecureChannel? = null
            tr.cancelHook = {
                try { ch?.sendJson(JSONObject().put("t", "cancel")) } catch (_: Exception) {}
                try { s.close() } catch (_: Exception) {}
            }
            if (tr.cancelRequested) throw Cancelled()
            s.connect(InetSocketAddress(peer.ip, peer.port), 6000)
            val inp = BufferedInputStream(s.getInputStream(), 64 shl 10)
            val out = BufferedOutputStream(s.getOutputStream(), Proto.BUF + (64 shl 10))

            val kp = Crypto.newKeyPair()
            val nC = Crypto.random(16)
            val bond = Prefs.bondFor(peer.id)
            val pc = Prefs.pairedPc
            val want = when {
                bond != null -> "bond"
                pc != null && pc.id == peer.id -> "pair"
                else -> "none"
            }
            Proto.write(
                out, JSONObject().put("t", "key").put("v", 2)
                    .put("id", Prefs.deviceId).put("name", Prefs.deviceName).put("os", "android")
                    .put("pub", Crypto.b64(kp.public.encoded)).put("n", Crypto.b64(nC)).put("psk", want)
            )
            s.soTimeout = 15_000
            val sk = Proto.read(inp)
            if (sk.optString("t") != "key") throw IOException("Karşı tarafın uygulaması güncel değil, ikisini de güncelle")
            val agreed = sk.optString("psk", "none")
            val psk = when (agreed) {
                "bond" -> bond ?: throw IOException("Güvenlik anahtarı uyuşmadı")
                "pair" -> pc?.key?.toByteArray(Charsets.UTF_8) ?: throw IOException("Güvenlik anahtarı uyuşmadı")
                else -> ByteArray(0)
            }
            val keys = Crypto.derive(kp, Crypto.unb64(sk.getString("pub")), nC, Crypto.unb64(sk.getString("n")), psk)
            val c = SecureChannel(inp, out, txKey = keys.c2s, rxKey = keys.s2c)
            ch = c
            tr.code = keys.code
            tr.status = if (agreed == "none") "Karşı tarafın onayı bekleniyor. Doğrulama kodu: ${keys.code}"
            else "Karşı tarafın onayı bekleniyor…"

            val files = JSONArray()
            items.forEach { files.put(JSONObject().put("p", it.name).put("s", it.size).put("k", resumeKey(it))) }
            val offer = JSONObject().put("t", "offer").put("files", files)
            if (text != null) offer.put("text", text)
            c.sendJson(offer)

            s.soTimeout = 130_000
            val r = c.recvJson()
            when (r.optString("t")) {
                "reject" -> return Result.REJECTED
                "cancel" -> return Result.REMOTE_CANCEL
                "accept" -> {}
                else -> throw IOException("Beklenmeyen cevap")
            }
            r.optString("bond", "").takeIf { it.isNotEmpty() }?.let {
                Prefs.setBond(peer.id, Crypto.unb64(it))
                Prefs.trust(peer.id, peer.name)
            }
            val offArr = r.optJSONArray("off") ?: JSONArray()
            val offsets = items.indices.map { i -> offArr.optLong(i, 0L).coerceIn(0L, items[i].size) }
            tr.resetTo(offsets.sum())
            tr.status = null
            s.soTimeout = 60_000

            val buf = ByteArray(Proto.BUF)
            var frames = 0
            items.forEachIndexed { i, it ->
                tr.current = it.name
                c.sendJson(JSONObject().put("t", "file").put("i", i))
                open(ctx, it, offsets[i]).use { stream ->
                    var left = it.size - offsets[i]
                    while (left > 0) {
                        if (tr.cancelRequested) throw Cancelled()
                        val n = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("Dosya okunamadı: ${it.name}")
                        c.send(SecureChannel.D, buf, 0, n)
                        left -= n
                        tr.add(n)
                        // Karşı taraf durdurduysa fark et
                        if (++frames % 8 == 0 && inp.available() > 0) {
                            val m = c.recvJson()
                            if (m.optString("t") == "cancel") return Result.REMOTE_CANCEL
                        }
                    }
                }
                tr.filesDone++
            }
            c.sendJson(JSONObject().put("t", "end"))
            val d = c.recvJson()
            return when (d.optString("t")) {
                "done" -> Result.DONE
                "cancel" -> Result.REMOTE_CANCEL
                else -> Result.FAILED
            }
        }
    }
}
