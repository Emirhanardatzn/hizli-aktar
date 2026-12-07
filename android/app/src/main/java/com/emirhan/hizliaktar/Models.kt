package com.emirhan.hizliaktar

import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

data class Peer(
    val id: String,
    val name: String,
    val os: String,
    val ip: String,
    val port: Int,
    val lastSeen: Long,
    val sticky: Boolean = false,
)

data class SendItem(val uri: Uri, val name: String, val size: Long)

class IncomingOffer(
    val senderId: String,
    val senderName: String,
    val files: List<Pair<String, Long>>,
    val text: String? = null,
    val code: String? = null,
) {
    val total: Long get() = files.sumOf { it.second }
    val latch = CountDownLatch(1)
    @Volatile var accepted = false
    @Volatile var always = false
}

class Transfer(
    val id: Int,
    val incoming: Boolean,
    val peerName: String,
    val total: Long,
    val count: Int,
) {
    private val done = AtomicLong(0)
    val doneBytes: Long get() = done.get()
    val files: MutableList<HistoryFile> = Collections.synchronizedList(mutableListOf())
    @Volatile var filesDone = 0
    @Volatile var current = ""
    @Volatile var status: String? = null
    @Volatile var finished = false
    @Volatile var success = false
    @Volatile var error: String? = null
    @Volatile private var t0 = 0L
    @Volatile private var t1 = 0L

    @Volatile var code: String? = null
    @Volatile var text: String? = null
    @Volatile var cancelRequested = false
    @Volatile var cancelHook: (() -> Unit)? = null
    @Volatile private var base = 0L

    fun add(n: Int) {
        if (t0 == 0L) t0 = SystemClock.elapsedRealtime()
        done.addAndGet(n.toLong())
    }

    /** Devam ederken zaten aktarılmış kısmı say (hız hesabını bozmadan). */
    fun resetTo(v: Long) {
        done.set(v)
        base = v
        t0 = 0L
    }

    fun cancel() {
        cancelRequested = true
        try { cancelHook?.invoke() } catch (_: Exception) {}
    }

    fun speed(): Double {
        if (t0 == 0L) return 0.0
        val end = if (finished && t1 != 0L) t1 else SystemClock.elapsedRealtime()
        val dt = (end - t0) / 1000.0
        return if (dt <= 0.05) 0.0 else (doneBytes - base) / dt
    }

    val fraction: Float
        get() = if (total <= 0) (if (finished) 1f else 0f) else (doneBytes.toFloat() / total).coerceIn(0f, 1f)

    fun finish(ok: Boolean, err: String?) {
        if (finished) return
        t1 = SystemClock.elapsedRealtime()
        success = ok
        error = err
        finished = true
        Hub.onFinished(this)
    }
}

/** PC ekranındaki QR koddan okunan eşleştirme bilgisi. */
data class PairedPc(
    val id: String,
    val name: String,
    val ssid: String,
    val pass: String,
    val key: String,
    val ips: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject()
        .put("id", id).put("name", name).put("ssid", ssid).put("pass", pass).put("key", key).put("ips", org.json.JSONArray(ips))
        .toString()

    companion object {
        fun fromJson(s: String?): PairedPc? = try {
            if (s == null) null else {
                val j = JSONObject(s)
                PairedPc(j.getString("id"), j.getString("name"), j.getString("ssid"), j.getString("pass"), j.getString("key"),
                    j.optJSONArray("ips")?.let { ips ->
                        (0 until minOf(ips.length(), 16)).map { ips.optString(it) }
                            .filter { android.util.Patterns.IP_ADDRESS.matcher(it).matches() && ':' !in it }
                    } ?: emptyList())
            }
        } catch (e: Exception) {
            null
        }

        fun fromQr(text: String): PairedPc? = try {
            val j = JSONObject(text)
            if (j.optString("app") != Proto.APP) null else fromJson(text)
        } catch (e: Exception) {
            null
        }
    }
}
