package com.emirhan.hizliaktar

import android.util.Base64
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Uçtan uca şifreleme: P-256 ECDH ile anahtar, AES-256-GCM ile veri (bkz. PROTOCOL.md). */
object Crypto {
    private val rnd = SecureRandom()

    fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
    fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    fun newKeyPair(): KeyPair {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"))
        return g.generateKeyPair()
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    class Keys(val c2s: ByteArray, val s2c: ByteArray, val code: String)

    fun derive(mine: KeyPair, peerPub: ByteArray, nClient: ByteArray, nServer: ByteArray, psk: ByteArray): Keys {
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPub))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(mine.private)
        ka.doPhase(pub, true)
        val z = ka.generateSecret()
        val base = sha256("HizliAktar/v2".toByteArray(), z, nClient, nServer, psk)
        val c = sha256(base, "code".toByteArray())
        val num = (ByteBuffer.wrap(c, 0, 4).int.toLong() and 0xFFFFFFFFL) % 10000
        return Keys(sha256(base, "c2s".toByteArray()), sha256(base, "s2c".toByteArray()), String.format("%04d", num))
    }
}

class Frame(val type: Byte, val buf: ByteArray, val off: Int, val len: Int) {
    fun json(): JSONObject = JSONObject(String(buf, off, len, Charsets.UTF_8))
}

/** Şifreli çift yönlü kanal. Yazma ve okuma ayrı kilitlerle korunur. */
class SecureChannel(
    private val inp: InputStream,
    private val out: OutputStream,
    txKey: ByteArray,
    rxKey: ByteArray,
) {
    companion object {
        const val J: Byte = 'J'.code.toByte()
        const val D: Byte = 'D'.code.toByte()
    }

    private val tx = SecretKeySpec(txKey, "AES")
    private val rx = SecretKeySpec(rxKey, "AES")
    private val txCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val rxCipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var txCtr = 0L
    private var rxCtr = 0L
    private val txLock = Any()

    private fun nonce(c: Long) = ByteBuffer.allocate(12).putInt(0).putLong(c).array()

    fun send(type: Byte, data: ByteArray, off: Int, len: Int) {
        synchronized(txLock) {
            val plain = ByteArray(len + 1)
            plain[0] = type
            System.arraycopy(data, off, plain, 1, len)
            txCipher.init(Cipher.ENCRYPT_MODE, tx, GCMParameterSpec(128, nonce(txCtr++)))
            val ct = txCipher.doFinal(plain)
            out.write(ByteBuffer.allocate(4).putInt(ct.size).array())
            out.write(ct)
        }
    }

    fun sendJson(o: JSONObject) {
        val b = o.toString().toByteArray(Charsets.UTF_8)
        send(J, b, 0, b.size)
        out.flush()
    }

    fun flush() = synchronized(txLock) { out.flush() }

    fun recv(): Frame {
        val head = readFully(4)
        val len = ByteBuffer.wrap(head).int
        if (len < 17 || len > (2 shl 20)) throw IOException("Geçersiz çerçeve")
        val ct = readFully(len)
        rxCipher.init(Cipher.DECRYPT_MODE, rx, GCMParameterSpec(128, nonce(rxCtr++)))
        val plain = try {
            rxCipher.doFinal(ct)
        } catch (e: Exception) {
            throw IOException("Güvenlik doğrulaması başarısız")
        }
        return Frame(plain[0], plain, 1, plain.size - 1)
    }

    fun recvJson(): JSONObject {
        val f = recv()
        if (f.type != J) throw IOException("Beklenmeyen veri")
        return f.json()
    }

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = inp.read(b, o, n - o)
            if (r < 0) throw EOFException("Bağlantı kapandı")
            o += r
        }
        return b
    }
}
