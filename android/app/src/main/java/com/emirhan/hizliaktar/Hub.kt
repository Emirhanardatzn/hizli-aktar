package com.emirhan.hizliaktar

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Uygulamanın merkezi: ağ, aktarımlar ve ekrandaki durum burada tutulur. */
object Hub {
    lateinit var app: Context
        private set
    lateinit var discovery: Discovery
        private set
    lateinit var server: TransferServer
        private set
    private var inited = false

    val transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val pendingOffer = MutableStateFlow<IncomingOffer?>(null)
    val selected = mutableStateListOf<SendItem>()

    private val nextId = AtomicInteger(1)
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var networking = false

    @Synchronized
    fun init(ctx: Context) {
        if (inited) return
        app = ctx.applicationContext
        Prefs.init(app)
        discovery = Discovery(app)
        server = TransferServer(app)
        inited = true
    }

    private var wifiCb: ConnectivityManager.NetworkCallback? = null

    /**
     * Uygulama internete ihtiyaç duymaz; Wi-Fi'ın interneti olmasa bile (PC ağı, hotspot)
     * tüm bağlantılarımızı Wi-Fi üzerinden yapalım. Yoksa Android mobil veriye yönlendiriyor.
     */
    private fun startWifiWatch() {
        if (wifiCb != null) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (OfflineLink.isActive) return
                cm.bindProcessToNetwork(network)
                discovery.restart()
            }

            override fun onLost(network: Network) {
                if (OfflineLink.isActive) return
                if (cm.boundNetworkForProcess == network) {
                    cm.bindProcessToNetwork(null)
                    discovery.restart()
                }
            }
        }
        try {
            cm.registerNetworkCallback(req, cb)
            wifiCb = cb
        } catch (e: Exception) {
            Log.w("Hub", "wifi watch", e)
        }
    }

    /** Uygulamayı (varsa) mevcut Wi-Fi ağına yeniden sabitler. */
    fun rebindWifi() {
        try {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
            @Suppress("DEPRECATION")
            val wifi = cm.allNetworks.firstOrNull {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            cm.bindProcessToNetwork(wifi)
        } catch (e: Exception) {
            Log.w("Hub", "rebind", e)
        }
    }

    private fun stopWifiWatch() {
        val cb = wifiCb ?: return
        try { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        wifiCb = null
    }

    @Synchronized
    fun startNetworking() {
        if (networking) return
        networking = true
        startWifiWatch()
        discovery.start()
        try {
            server.start()
        } catch (e: Exception) {
            Log.e("Hub", "server start", e)
        }
    }

    @Synchronized
    fun stopNetworking() {
        networking = false
        stopWifiWatch()
        discovery.stop()
        server.stop()
    }

    fun helloJson(): JSONObject = JSONObject()
        .put("t", "hello").put("id", Prefs.deviceId).put("name", Prefs.deviceName)
        .put("os", "android").put("port", Proto.TCP_PORT)

    fun newTransfer(incoming: Boolean, peer: String, total: Long, count: Int): Transfer {
        val t = Transfer(nextId.getAndIncrement(), incoming, peer, total, count)
        transfers.update { listOf(t) + it }
        updateLocks()
        return t
    }

    fun onFinished(t: Transfer) {
        updateLocks()
        transfers.update { it.toList() }
        HizliService.instance?.onTransferFinished(t)
    }

    fun clearFinished() {
        transfers.update { l -> l.filter { !it.finished } }
    }

    fun sendTo(peer: Peer, items: List<SendItem>) {
        thread(isDaemon = true, name = "send") { TransferClient.send(app, peer, items) }
    }

    /** Karşı taraf dosya göndermek istediğinde kullanıcıya sorar (en fazla 2 dk bekler). */
    fun askAccept(o: IncomingOffer): Boolean {
        pendingOffer.value = o
        HizliService.instance?.showOffer(o)
        val answered = o.latch.await(120, TimeUnit.SECONDS)
        if (pendingOffer.value === o) pendingOffer.value = null
        HizliService.instance?.cancelOffer()
        if (answered && o.accepted && o.always) Prefs.trust(o.senderId)
        return answered && o.accepted
    }

    fun decide(o: IncomingOffer, accept: Boolean, always: Boolean) {
        o.accepted = accept
        o.always = always
        o.latch.countDown()
        if (pendingOffer.value === o) pendingOffer.value = null
    }

    @SuppressLint("WakelockTimeout")
    @Synchronized
    private fun updateLocks() {
        val active = transfers.value.any { !it.finished }
        try {
            if (active && wakeLock == null) {
                val wm = app.getSystemService(WifiManager::class.java)
                @Suppress("DEPRECATION")
                wifiLocks = listOf(
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hizli-hp"),
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "hizli-ll"),
                ).onEach { it.setReferenceCounted(false); it.acquire() }
                val pm = app.getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HizliAktar:transfer").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else if (!active && wakeLock != null) {
                wifiLocks.forEach { try { it.release() } catch (_: Exception) {} }
                wifiLocks = emptyList()
                try { wakeLock?.release() } catch (_: Exception) {}
                wakeLock = null
            }
        } catch (e: Exception) {
            Log.w("Hub", "locks", e)
        }
    }
}
