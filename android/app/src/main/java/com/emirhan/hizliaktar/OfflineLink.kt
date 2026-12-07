package com.emirhan.hizliaktar

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

/**
 * İnternetsiz bağlantı.
 * 1. yol (varsayılan): Wi-Fi Direct ile PC'nin ağına katıl — telefonun normal Wi-Fi'ı ve interneti AÇIK kalır
 *    (Quick Share'in yaptığı gibi).
 * 2. yol (yedek): Telefonun Wi-Fi'ını geçici olarak PC'nin ağına bağla — bu sırada Wi-Fi interneti gider.
 */
object OfflineLink {
    enum class Mode { NONE, P2P, WIFI }

    val state = MutableStateFlow("")
    val connected = MutableStateFlow(false)
    @Volatile var mode = Mode.NONE
        private set
    val isActive: Boolean get() = mode != Mode.NONE

    private val handler = Handler(Looper.getMainLooper())
    private var p2p: WifiP2pManager? = null
    @Volatile private var channel: WifiP2pManager.Channel? = null
    private var wifiCb: ConnectivityManager.NetworkCallback? = null

    /** Kendiliğinden kurulan bağlantı mı? (Öyleyse interneti kesen yedek yola geçilmez, iş bitince kapatılır.) */
    @Volatile var auto = false
        private set

    fun connect(ctx: Context, pc: PairedPc, auto: Boolean = false) {
        val app = ctx.applicationContext
        disconnect(app)
        this.auto = auto
        val mgr = app.getSystemService(WifiP2pManager::class.java)
        val cfg = try {
            WifiP2pConfig.Builder().setNetworkName(pc.ssid).setPassphrase(pc.pass).build()
        } catch (e: Exception) {
            null
        }
        if (mgr == null || cfg == null) {
            if (auto) { this.auto = false; return }
            connectWifi(app, pc, "")
            return
        }
        val ch = mgr.initialize(app, Looper.getMainLooper(), null)
        p2p = mgr
        channel = ch
        mode = Mode.P2P
        // Wi-Fi Direct trafiği için uygulamayı normal ağa sabitleme
        app.getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
        state.value = "PC'ye bağlanılıyor… (internetin açık kalır)"
        connected.value = false

        val doConnect = Runnable { p2pConnect(app, pc, mgr, ch, cfg) }
        try {
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { handler.postDelayed(doConnect, 400) }
                override fun onFailure(reason: Int) { handler.post(doConnect) }
            })
        } catch (e: Exception) {
            handler.post(doConnect)
        }
    }

    /** Connect to the radio selected in Android's nearby list, without saved credentials. */
    @SuppressLint("MissingPermission")
    fun connectNearby(ctx: Context, peer: DirectPeer) {
        val app = ctx.applicationContext
        disconnect(app)
        val mgr = app.getSystemService(WifiP2pManager::class.java) ?: return
        val ch = mgr.initialize(app, Looper.getMainLooper(), null) ?: return
        p2p = mgr
        channel = ch
        mode = Mode.P2P
        app.getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
        state.value = "${peer.name} ile bağlantı kuruluyor…"
        val config = WifiP2pConfig().apply {
            deviceAddress = peer.address
            wps.setup = android.net.wifi.WpsInfo.PBC
            groupOwnerIntent = 0
        }
        fun fail(message: String) {
            if (channel !== ch) return
            disconnect(app)
            state.value = message
        }
        fun watchGroup() {
            if (channel !== ch || !connected.value) return
            mgr.requestConnectionInfo(ch) { info ->
                if (channel !== ch) return@requestConnectionInfo
                if (info?.groupFormed != true) fail("Wi-Fi Direct bağlantısı kapandı.")
                else handler.postDelayed({ watchGroup() }, 4000)
            }
        }
        fun checkGroup(attempt: Int) {
            if (channel !== ch) return
            mgr.requestConnectionInfo(ch) { info ->
                if (channel !== ch) return@requestConnectionInfo
                if (info?.groupFormed == true) {
                    val owner = info.groupOwnerAddress?.hostAddress
                    state.value = "Wi-Fi Direct bağlı. HızlıAktar aranıyor…"
                    thread(isDaemon = true) {
                        repeat(8) {
                            if (channel !== ch) return@thread
                            val found = if (!info.isGroupOwner && owner != null) Hub.discovery.probe(owner, 1500)
                                else Hub.discovery.peers.value.values.firstOrNull { it.os == "windows" }
                            if (found != null) {
                                handler.post { if (channel === ch) { connected.value = true; state.value = "${found.name} bağlı"; watchGroup() } }
                                return@thread
                            }
                            Thread.sleep(800)
                        }
                        handler.post { fail("Wi-Fi Direct kuruldu, ancak bilgisayardaki HızlıAktar yanıt vermedi.") }
                    }
                } else if (attempt < 30) handler.postDelayed({ checkGroup(attempt + 1) }, 1000)
                else fail("Bilgisayar Wi-Fi Direct bağlantısını tamamlamadı. PC'de bağlantı isteği varsa kabul et.")
            }
        }
        try {
            mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { checkGroup(0) }
                override fun onFailure(reason: Int) { fail("Wi-Fi Direct bağlantısı kurulamadı (kod $reason).") }
            })
        } catch (e: Exception) { fail("Bağlantı başlatılamadı: ${e.localizedMessage}") }
    }

    @SuppressLint("MissingPermission")
    private fun p2pConnect(app: Context, pc: PairedPc, mgr: WifiP2pManager, ch: WifiP2pManager.Channel, cfg: WifiP2pConfig) {
        if (mode != Mode.P2P) return
        try {
            mgr.connect(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { poll(app, pc, 0) }
                override fun onFailure(reason: Int) { fallback(app, pc, "kod $reason") }
            })
        } catch (e: SecurityException) {
            fallback(app, pc, "izin yok")
        } catch (e: Exception) {
            fallback(app, pc, e.message ?: "hata")
        }
    }

    private fun poll(app: Context, pc: PairedPc, n: Int) {
        if (mode != Mode.P2P) return
        val mgr = p2p ?: return
        val ch = channel ?: return
        mgr.requestConnectionInfo(ch) { info ->
            if (mode != Mode.P2P) return@requestConnectionInfo
            val go = info?.groupOwnerAddress?.hostAddress
            if (info != null && info.groupFormed && go != null) {
                state.value = "Bağlandı: ${pc.name} ✓  İnternetin de açık."
                connected.value = true
                Hub.discovery.restart()
                thread(isDaemon = true) {
                    Thread.sleep(600)
                    for (ip in listOf(go, "192.168.137.1").distinct()) {
                        if (Hub.discovery.probe(ip) != null) break
                    }
                }
            } else if (n < 25) {
                handler.postDelayed({ poll(app, pc, n + 1) }, 1000)
            } else {
                fallback(app, pc, "zaman aşımı")
            }
        }
    }

    private fun fallback(app: Context, pc: PairedPc, why: String) {
        cleanupP2p()
        if (auto) {
            // Arka planda denendi, olmadı: interneti kesecek yola geçme, sessizce bırak (sonra tekrar denenir)
            mode = Mode.NONE
            auto = false
            connected.value = false
            state.value = ""
            return
        }
        connectWifi(app, pc, "Wi-Fi Direct olmadı ($why). Diğer yol deneniyor — bu yolda Wi-Fi interneti geçici gider. ")
    }

    /** Yedek yol: Wi-Fi'ı geçici olarak PC'nin ağına bağlar. */
    private fun connectWifi(app: Context, pc: PairedPc, prefix: String) {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val key = pc.ssid.removePrefix("DIRECT-")
        val spec = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher(".*$key.*", PatternMatcher.PATTERN_SIMPLE_GLOB))
            .setWpa2Passphrase(pc.pass)
            .build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cm.bindProcessToNetwork(network)
                state.value = "Bağlandı: ${pc.name} ✓"
                connected.value = true
                Hub.discovery.restart()
                val gw = try {
                    cm.getLinkProperties(network)?.routes
                        ?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress
                } catch (e: Exception) {
                    null
                }
                thread(isDaemon = true) {
                    Thread.sleep(800)
                    for (ip in listOfNotNull(gw, "192.168.137.1").distinct()) {
                        if (Hub.discovery.probe(ip) != null) break
                    }
                }
            }

            override fun onUnavailable() {
                state.value = "PC ağı bulunamadı. PC'de durum \"Açık ✓\" mu?"
                connected.value = false
                wifiCb = null
                mode = Mode.NONE
                Hub.rebindWifi()
            }

            override fun onLost(network: Network) {
                cm.bindProcessToNetwork(null)
                state.value = "Bağlantı koptu"
                connected.value = false
                Hub.discovery.restart()
            }
        }
        wifiCb = c
        mode = Mode.WIFI
        connected.value = false
        state.value = prefix + "Bağlanıyor… (çıkan pencerede ağı seçip \"Bağlan\" de)"
        try {
            cm.requestNetwork(req, c, 60_000)
        } catch (e: Exception) {
            state.value = "Hata: ${e.message}"
            wifiCb = null
            mode = Mode.NONE
        }
    }

    private fun cleanupP2p() {
        val mgr = p2p
        val ch = channel
        if (mgr != null && ch != null) {
            try { mgr.cancelConnect(ch, null) } catch (_: Exception) {}
            try { mgr.removeGroup(ch, null) } catch (_: Exception) {}
            try { ch.close() } catch (_: Exception) {}
        }
        p2p = null
        channel = null
        if (mode == Mode.P2P) mode = Mode.NONE
    }

    fun disconnect(ctx: Context) {
        val app = ctx.applicationContext
        handler.removeCallbacksAndMessages(null)
        val wasActive = isActive
        cleanupP2p()
        wifiCb?.let {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            try { cm?.unregisterNetworkCallback(it) } catch (_: Exception) {}
            cm?.bindProcessToNetwork(null)
        }
        wifiCb = null
        mode = Mode.NONE
        auto = false
        connected.value = false
        state.value = ""
        if (wasActive) {
            Hub.rebindWifi()
            Hub.discovery.restart()
        }
    }
}
