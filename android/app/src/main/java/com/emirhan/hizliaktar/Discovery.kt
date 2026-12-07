package com.emirhan.hizliaktar

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Yakındaki cihazları UDP yayınıyla bulur (Quick Share'deki "yakındaki cihazlar" listesi). */
class Discovery(private val ctx: Context) {
    private val _peers = MutableStateFlow<Map<String, Peer>>(emptyMap())
    val peers: StateFlow<Map<String, Peer>> = _peers

    private val gen = AtomicInteger(0)
    @Volatile private var socket: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null

    /** Arka planda pil için: seyrek duyuru, yayın dinleme kilidi yok. */
    @Volatile var lowPower = false
        private set

    @Synchronized
    fun setLowPower(v: Boolean) {
        lowPower = v
        if (socket != null) {
            if (v) releaseLock() else acquireLock()
        }
    }

    private fun acquireLock() {
        if (lock != null) return
        try {
            val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
            lock = wm?.createMulticastLock("hizliaktar")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "multicast lock", e)
        }
    }

    private fun releaseLock() {
        try { lock?.release() } catch (_: Exception) {}
        lock = null
    }

    val running: Boolean get() = socket != null

    @Synchronized
    fun start() {
        if (socket != null) return
        if (!lowPower) acquireLock()
        val s = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(Proto.UDP_PORT))
            }
        } catch (e: Exception) {
            Log.e(TAG, "udp bind", e)
            return
        }
        socket = s
        val g = gen.incrementAndGet()
        thread(isDaemon = true, name = "disc-rx") { rxLoop(s, g) }
        thread(isDaemon = true, name = "disc-tx") { txLoop(s, g) }
    }

    @Synchronized
    fun stop() {
        gen.incrementAndGet()
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        releaseLock()
    }

    fun restart() {
        stop()
        start()
    }

    fun upsert(p: Peer) {
        _peers.update { it + (p.id to p) }
    }

    private fun announce(reply: Boolean): ByteArray = JSONObject()
        .put("app", Proto.APP).put("t", "ann")
        .put("id", Prefs.deviceId).put("name", Prefs.deviceName)
        .put("os", "android").put("port", Proto.TCP_PORT).put("reply", reply)
        .toString().toByteArray(Charsets.UTF_8)

    private fun broadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try { list.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    ia.broadcast?.let { list.add(it) }
                }
            }
        } catch (_: Exception) {}
        return list.distinct()
    }

    private fun txLoop(s: DatagramSocket, g: Int) {
        while (g == gen.get()) {
            try {
                val data = announce(false)
                for (addr in broadcastAddresses()) {
                    try { s.send(DatagramPacket(data, data.size, addr, Proto.UDP_PORT)) } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
            prune()
            try { Thread.sleep(if (lowPower) 10_000 else 2000) } catch (_: InterruptedException) { break }
        }
    }

    private fun rxLoop(s: DatagramSocket, g: Int) {
        val buf = ByteArray(4096)
        while (g == gen.get()) {
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val j = JSONObject(String(p.data, 0, p.length, Charsets.UTF_8))
                if (j.optString("app") != Proto.APP) continue
                val id = j.optString("id")
                if (id.isEmpty() || id == Prefs.deviceId) continue
                val ip = p.address.hostAddress ?: continue
                val isNew = !_peers.value.containsKey(id)
                upsert(
                    Peer(
                        id = id,
                        name = j.optString("name", "Cihaz"),
                        os = j.optString("os", "?"),
                        ip = ip,
                        port = j.optInt("port", Proto.TCP_PORT),
                        lastSeen = SystemClock.elapsedRealtime(),
                    )
                )
                if (isNew && !j.optBoolean("reply")) {
                    val d = announce(true)
                    try { s.send(DatagramPacket(d, d.size, p.address, Proto.UDP_PORT)) } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                if (g != gen.get()) break
            }
        }
    }

    private fun prune() {
        val now = SystemClock.elapsedRealtime()
        _peers.update { m -> m.filterValues { it.sticky || now - it.lastSeen < 25_000 } }
    }

    /** Doğrudan IP'ye "merhaba" der; cevap gelirse listeye ekler. */
    fun probe(ip: String): Peer? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(ip, Proto.TCP_PORT), 3000)
            s.soTimeout = 3000
            Proto.write(BufferedOutputStream(s.getOutputStream()), JSONObject().put("t", "hello"))
            val j = Proto.read(BufferedInputStream(s.getInputStream()))
            val p = Peer(
                id = j.getString("id"),
                name = j.optString("name", "Cihaz"),
                os = j.optString("os", "?"),
                ip = ip,
                port = j.optInt("port", Proto.TCP_PORT),
                lastSeen = SystemClock.elapsedRealtime(),
                sticky = true,
            )
            if (p.id != Prefs.deviceId) upsert(p)
            p
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "HizliDiscovery"
    }
}
