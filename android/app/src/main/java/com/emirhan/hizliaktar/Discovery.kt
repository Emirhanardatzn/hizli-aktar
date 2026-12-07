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
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Yakındaki cihazları bulur ve listeyi canlı tutar (bkz. PROTOCOL.md):
 * yayın + doğrudan duyuru, kapanırken "bye", sessiz kalanı TCP ile yoklama, yenilemede ağ taraması.
 */
class Discovery(private val ctx: Context) {
    private val _peers = MutableStateFlow<Map<String, Peer>>(emptyMap())
    val peers: StateFlow<Map<String, Peer>> = _peers
    val scanning = MutableStateFlow(false)

    private val gen = AtomicInteger(0)
    @Volatile private var socket: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private val probing = Collections.synchronizedSet(HashSet<String>())
    private val pool = Executors.newFixedThreadPool(8)

    /** Arka planda pil için: seyrek duyuru, yayın dinleme kilidi yok. */
    @Volatile var lowPower = false
        private set

    val running: Boolean get() = socket != null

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

    @Synchronized
    fun start() {
        if (socket != null) return
        if (!lowPower) acquireLock()
        val s = try {
            MulticastSocket(null as java.net.SocketAddress?).apply {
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
        // Son görülen cihazları hemen yokla (yayın engelli ağlarda da bulunsun)
        (Prefs.lastIps() + Prefs.pairedPc?.ips.orEmpty()).distinct().forEach { ip -> pool.execute { probe(ip, 1500) } }
    }

    /** Kapanırken diğer cihazlara "çıkıyorum" der. */
    @Synchronized
    fun stop() {
        val s = socket
        gen.incrementAndGet()
        socket = null
        releaseLock()
        if (s != null) {
            val bye = JSONObject().put("app", Proto.APP).put("v", 2).put("t", "bye").put("id", Prefs.deviceId)
                .toString().toByteArray(Charsets.UTF_8)
            val ips = _peers.value.values.map { it.ip }
            thread(isDaemon = true) {
                val targets = broadcastAddresses() + ips.mapNotNull { ip -> try { InetAddress.getByName(ip) } catch (e: Exception) { null } }
                repeat(2) {
                    for (a in targets) try { s.send(DatagramPacket(bye, bye.size, a, Proto.UDP_PORT)) } catch (_: Exception) {}
                    try { Thread.sleep(80) } catch (_: Exception) {}
                }
                try { s.close() } catch (_: Exception) {}
            }
        }
    }

    fun restart() {
        stop()
        // Eski soket kapanırken portu bıraksın
        try { Thread.sleep(250) } catch (_: Exception) {}
        start()
    }

    fun upsert(p: Peer) {
        val isNew = !_peers.value.containsKey(p.id)
        _peers.update { it + (p.id to p) }
        Prefs.refreshTrustedName(p.id, p.name)
        if (isNew) Prefs.rememberIp(p.ip)
    }

    private fun remove(id: String) {
        _peers.update { it - id }
    }

    private fun announce(reply: Boolean): ByteArray = JSONObject()
        .put("app", Proto.APP).put("v", 2).put("t", "ann")
        .put("id", Prefs.deviceId).put("name", Prefs.deviceName)
        .put("os", "android").put("port", Proto.TCP_PORT).put("reply", reply)
        .toString().toByteArray(Charsets.UTF_8)

    private fun broadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try { list.add(InetAddress.getByName("255.255.255.255")); list.add(InetAddress.getByName(GROUP)) } catch (_: Exception) {}
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { list.add(it) }
            }
        } catch (_: Exception) {}
        return list.distinct()
    }

    private fun sendAnnounce(s: DatagramSocket) {
        val data = announce(false)
        val targets = broadcastAddresses() + _peers.value.values.mapNotNull { p ->
            try { InetAddress.getByName(p.ip) } catch (e: Exception) { null }
        }
        for (a in targets.distinct()) {
            try { s.send(DatagramPacket(data, data.size, a, Proto.UDP_PORT)) } catch (_: Exception) {}
        }
    }

    private fun txLoop(s: DatagramSocket, g: Int) {
        if (s is MulticastSocket) {
            val group = InetSocketAddress(GROUP, Proto.UDP_PORT)
            try {
                for (network in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    try {
                        if (network.isUp && !network.isLoopback && network.supportsMulticast() &&
                            network.interfaceAddresses.any { it.address is Inet4Address }) {
                            s.joinGroup(group, network)
                        }
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) { Log.w(TAG, "multicast", e) }
        }
        // Açılışta hızlı bir patlama, sonra düzenli aralık
        repeat(3) {
            if (g != gen.get()) return
            try { sendAnnounce(s) } catch (_: Exception) {}
            try { Thread.sleep(400) } catch (_: InterruptedException) { return }
        }
        while (g == gen.get()) {
            try { sendAnnounce(s) } catch (_: Exception) {}
            checkLiveness()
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
                if (j.optString("t") == "bye") {
                    remove(id)
                    continue
                }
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

    /** 6 sn'dir sesi çıkmayanı yokla; uzun süredir haber yoksa listeden çıkar. */
    private fun checkLiveness() {
        val now = SystemClock.elapsedRealtime()
        val ttl = if (lowPower) 40_000 else 12_000
        _peers.value.values.forEach { p ->
            if (now - p.lastSeen > 6_000 && probing.add(p.id)) {
                pool.execute {
                    try {
                        val alive = probe(p.ip, 1500) != null
                        val last = _peers.value[p.id]?.lastSeen ?: 0
                        if (!alive && SystemClock.elapsedRealtime() - last > ttl) remove(p.id)
                    } finally {
                        probing.remove(p.id)
                    }
                }
            }
        }
    }

    /** Doğrudan IP'ye "merhaba" der; cevap gelirse listeye ekler. */
    fun probe(ip: String, timeout: Int = 3000): Peer? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(ip, Proto.TCP_PORT), timeout)
            s.soTimeout = timeout
            Proto.write(BufferedOutputStream(s.getOutputStream()), Hub.helloJson())
            val j = Proto.read(BufferedInputStream(s.getInputStream()))
            require(j.optString("t") == "hello" && j.getString("id").isNotBlank())
            val p = Peer(
                id = j.getString("id"),
                name = j.optString("name", "Cihaz"),
                os = j.optString("os", "?"),
                ip = ip,
                port = j.optInt("port", Proto.TCP_PORT),
                lastSeen = SystemClock.elapsedRealtime(),
            )
            if (p.id != Prefs.deviceId) upsert(p)
            p
        }
    } catch (e: Exception) {
        null
    }

    /** Yenile: hemen duyur, bilinenleri yokla, kendi yerel ağını (/24) tara. */
    fun refresh() {
        if (scanning.value) return
        scanning.value = true
        thread(isDaemon = true, name = "disc-scan") {
            try {
                socket?.let { s -> repeat(3) { sendAnnounce(s); Thread.sleep(150) } }
                val mine = HashSet<String>()
                val targets = LinkedHashSet<String>()
                targets.addAll(Prefs.pairedPc?.ips.orEmpty())
                targets.addAll(Prefs.lastIps())
                _peers.value.values.forEach { targets.add(it.ip) }
                try {
                    val ifs = NetworkInterface.getNetworkInterfaces()
                    while (ifs != null && ifs.hasMoreElements()) {
                        val ni = ifs.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        val name = ni.name ?: ""
                        if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) continue
                        for (ia in ni.interfaceAddresses) {
                            val a = ia.address as? Inet4Address ?: continue
                            if (!a.isSiteLocalAddress) continue
                            val ip = a.hostAddress ?: continue
                            mine.add(ip)
                            val prefix = ip.substringBeforeLast('.')
                            for (i in 1..254) targets.add("$prefix.$i")
                        }
                    }
                } catch (_: Exception) {}
                targets.removeAll(mine)
                val scanPool = Executors.newFixedThreadPool(48)
                targets.forEach { ip -> scanPool.execute { probe(ip, 450) } }
                scanPool.shutdown()
                scanPool.awaitTermination(12, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                scanning.value = false
            }
        }
    }

    companion object {
        private const val GROUP = "239.255.71.100"
        private const val TAG = "HizliDiscovery"
    }
}
