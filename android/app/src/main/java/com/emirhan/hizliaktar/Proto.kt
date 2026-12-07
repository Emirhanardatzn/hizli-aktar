package com.emirhan.hizliaktar

import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Telefon ve PC'nin konuştuğu ortak dil.
 * Her mesaj: 4 byte uzunluk (big-endian) + UTF-8 JSON. Dosya içeriği "file" mesajından hemen sonra ham byte olarak gelir.
 */
object Proto {
    const val APP = "HizliAktar"
    const val UDP_PORT = 47100
    const val TCP_PORT = 47101
    const val BUF = 1 shl 20 // 1 MB

    fun write(out: OutputStream, obj: JSONObject) {
        val body = obj.toString().toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(4).putInt(body.size).array())
        out.write(body)
        out.flush()
    }

    fun read(inp: InputStream): JSONObject {
        val len = ByteBuffer.wrap(readFully(inp, 4)).int
        if (len < 0 || len > (1 shl 20)) throw IOException("Geçersiz mesaj")
        return JSONObject(String(readFully(inp, len), Charsets.UTF_8))
    }

    private fun readFully(inp: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = inp.read(b, o, n - o)
            if (r < 0) throw EOFException("Bağlantı kapandı")
            o += r
        }
        return b
    }

    fun safeName(raw: String): String {
        var s = raw.substringAfterLast('/').substringAfterLast('\\')
        s = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().trimEnd('.')
        if (s.isEmpty()) s = "dosya"
        if (s.length > 180) {
            val ext = s.substringAfterLast('.', "")
            s = s.take(150) + if (ext.isNotEmpty() && ext.length < 10) ".$ext" else ""
        }
        return s
    }
}

/** "Klasör/alt/ad.jpg" gibi göreli yolu güvenli parçalara ayırır (en fazla 8 klasör, ".." yok). */
fun safeSegments(rel: String): List<String> {
    val parts = rel.replace('\\', '/').split('/')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .map { Proto.safeName(it) }
    if (parts.isEmpty()) return listOf("dosya")
    return parts.takeLast(9)
}

fun isUrl(text: String): Boolean {
    val t = text.trim()
    return (t.startsWith("http://") || t.startsWith("https://")) && !t.contains(' ') && !t.contains('\n')
}

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.2f GB", b / 1073741824.0)
    b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
    b >= 1024 -> String.format("%.0f KB", b / 1024.0)
    else -> "$b B"
}

fun fmtSpeed(bps: Double): String =
    if (bps >= 1048576) String.format("%.1f MB/sn", bps / 1048576) else String.format("%.0f KB/sn", bps / 1024)
