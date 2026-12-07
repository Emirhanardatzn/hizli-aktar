package com.emirhan.hizliaktar

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.TileService
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Uygulamanın merkezi: ağ, aktarımlar, görünürlük ve ekrandaki durum.
 *
 * Pil kuralı: Ağ yalnızca (a) uygulama ekrandayken, (b) "görünür" modu açıkken ya da
 * (c) bir aktarım sürerken çalışır. Arka plan servisi (bildirim) yalnızca (b) ve (c)'de vardır.
 */
object Hub {
    lateinit var app: Context
        private set
    lateinit var discovery: Discovery
        private set
    lateinit var server: TransferServer
        private set
    private lateinit var lanService: LanService
    private var inited = false

    val transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val pendingOffer = MutableStateFlow<IncomingOffer?>(null)
    val selected = mutableStateListOf<SendItem>()
    val pendingText = MutableStateFlow<String?>(null)
    val visible = MutableStateFlow(false)

    private val nextId = AtomicInteger(1)
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var networking = false
    @Volatile private var uiCount = 0
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun init(ctx: Context) {
        if (inited) return
        app = ctx.applicationContext
        Crash.install(app)
        Prefs.init(app)
        HistoryStore.init(app)
        Notifs.ensureChannels(app)
        lanService = LanService(app)
        discovery = Discovery(app)
        server = TransferServer(app)
        inited = true
        visible.value = isVisible()
    }

    // ───────────── Görünürlük ve yaşam döngüsü ─────────────

    fun isVisible(): Boolean = Prefs.alwaysVisible || System.currentTimeMillis() < Prefs.visibleUntil

    fun visibleMinutesLeft(): Int =
        ((Prefs.visibleUntil - System.currentTimeMillis()) / 60_000L + 1).toInt().coerceAtLeast(0)

    fun hasActiveTransfers(): Boolean = transfers.value.any { !it.finished }

    fun needsBackground(): Boolean = isVisible() || hasActiveTransfers() || ShareServer.state.value != null

    fun onUiStart() {
        uiCount++
        main.removeCallbacks(idleCheck)
        startNetworking()
        discovery.setLowPower(false)
        refresh()
        main.removeCallbacks(autoScan)
        main.postDelayed(autoScan, 4000)
        main.removeCallbacks(autoJoin)
        main.postDelayed(autoJoin, 7000)
    }

    /** Ekran açıkken kimse görünmüyorsa ağı kendiliğinden tara (4 sn sonra, sonra 30 sn'de bir). */
    private val autoScan = object : Runnable {
        override fun run() {
            if (uiCount == 0) return
            if (discovery.peers.value.isEmpty() && !discovery.scanning.value) discovery.refresh()
            main.postDelayed(this, 30_000)
        }
    }

    /**
     * Eşleşmiş PC aynı Wi-Fi'da görünmüyorsa (yurt/okul ağları cihazları birbirinden ayırabilir)
     * PC'nin kendi ağına Wi-Fi Direct ile kendiliğinden katıl. Telefonun interneti kesilmez.
     */
    private var lastAutoJoin = 0L
    private val autoJoin = object : Runnable {
        override fun run() {
            if (uiCount == 0) return
            val pc = Prefs.pairedPc
            val now = android.os.SystemClock.elapsedRealtime()
            if (pc != null && !OfflineLink.isActive && discovery.peers.value.values.none { it.id == pc.id } &&
                now - lastAutoJoin > 45_000 && hasP2pPermission()
            ) {
                lastAutoJoin = now
                Log.i("Hub", "PC görünmüyor, doğrudan bağlanılıyor")
                OfflineLink.connect(app, pc, auto = true)
            }
            main.postDelayed(this, 10_000)
        }
    }

    fun hasP2pPermission(): Boolean {
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.NEARBY_WIFI_DEVICES
        else android.Manifest.permission.ACCESS_FINE_LOCATION
        return androidx.core.content.ContextCompat.checkSelfPermission(app, perm) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun onUiStop() {
        uiCount = (uiCount - 1).coerceAtLeast(0)
        if (uiCount == 0) {
            discovery.setLowPower(true)
            main.postDelayed(idleCheck, 20_000)   // dosya seçerken kısa süre ayrılınca listeden düşme
        }
    }

    private val idleCheck = Runnable { refresh() }

    /** Gerekenleri aç, gereksizleri kapat. */
    fun refresh() {
        val vis = isVisible()
        visible.value = vis
        val needBg = needsBackground()
        if (needBg) {
            startNetworking()
            if (HizliService.instance == null) HizliService.start(app)
        } else {
            HizliService.instance?.stopNow()
            if (uiCount == 0 && OfflineLink.auto) OfflineLink.disconnect(app)
            if (uiCount == 0) stopNetworking()
        }
        try { TileService.requestListeningState(app, ComponentName(app, HizliTile::class.java)) } catch (_: Exception) {}
    }

    fun setVisibleFor(minutes: Int) {
        Prefs.visibleUntil = System.currentTimeMillis() + minutes * 60_000L
        refresh()
    }

    fun setAlwaysVisible(on: Boolean) {
        Prefs.alwaysVisible = on
        if (!on) Prefs.visibleUntil = 0
        refresh()
    }

    fun turnOffVisibility() {
        Prefs.alwaysVisible = false
        Prefs.visibleUntil = 0
        refresh()
    }

    // ───────────── Ağ ─────────────

    private var wifiCb: ConnectivityManager.NetworkCallback? = null

    /**
     * Uygulama internete ihtiyaç duymaz; Wi-Fi'ın interneti olmasa bile (PC ağı, hotspot)
     * bağlantılarımızı Wi-Fi üzerinden yapalım. Yoksa Android mobil veriye yönlendiriyor.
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
            lanService.start()
        } catch (e: Exception) {
            Log.e("Hub", "server start", e)
        }
    }

    @Synchronized
    fun stopNetworking() {
        if (!networking) return
        networking = false
        stopWifiWatch()
        discovery.stop()
        lanService.stop()
        server.stop()
        ShareServer.stop()
    }

    fun helloJson(): JSONObject = JSONObject()
        .put("t", "hello").put("id", Prefs.deviceId).put("name", Prefs.deviceName)
        .put("os", "android").put("port", Proto.TCP_PORT)

    // ───────────── Aktarımlar ─────────────

    fun newTransfer(incoming: Boolean, peer: String, total: Long, count: Int): Transfer {
        val t = Transfer(nextId.getAndIncrement(), incoming, peer, total, count)
        transfers.update { listOf(t) + it }
        updateLocks()
        // Aktarım sürerken uygulama arka plana atılsa da devam etsin
        main.post { if (HizliService.instance == null) HizliService.start(app) }
        return t
    }

    fun onFinished(t: Transfer) {
        updateLocks()
        transfers.update { it.toList() }
        HistoryStore.add(t.incoming, t.peerName, t.success, t.files.toList())
        HizliService.instance?.onTransferFinished(t)
        main.postDelayed({ refresh() }, 1500)
    }

    fun clearFinished() {
        transfers.update { l -> l.filter { !it.finished } }
    }

    fun sendTo(peers: List<Peer>, items: List<SendItem>, text: String?) {
        peers.forEach { p ->
            thread(isDaemon = true, name = "send") { TransferClient.send(app, p, items, text) }
        }
    }

    fun cancel(t: Transfer) {
        thread(isDaemon = true) { t.cancel() }
    }

    fun refreshPeers() {
        startNetworking()
        discovery.refresh()
    }

    // Kopup yeniden bağlanan, zaten kabul edilmiş aktarımı tekrar sorma
    private val accepted = HashMap<String, Pair<Long, Set<String>>>()

    @Synchronized
    fun rememberAccepted(id: String, keys: Set<String>) {
        if (keys.isEmpty()) return
        val old = accepted[id]?.second ?: emptySet()
        accepted[id] = (System.currentTimeMillis() + 30 * 60_000L) to (old + keys)
    }

    @Synchronized
    fun wasRecentlyAccepted(id: String, keys: Set<String>): Boolean {
        val e = accepted[id] ?: return false
        if (System.currentTimeMillis() > e.first) return false
        return keys.isNotEmpty() && e.second.containsAll(keys)
    }

    /** Gelen yazı: panoya kopyalanır; link ise açılır (uygulama ekrandaysa) ya da bildirimden açılabilir. */
    fun onTextReceived(sender: String, text: String) {
        main.post {
            try {
                val cm = app.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("HızlıAktar", text))
            } catch (_: Exception) {}
            val url = isUrl(text)
            if (url && uiCount > 0) {
                try {
                    app.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(text.trim()))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Exception) {}
            }
            Notifs.text(app, sender, text, url)
        }
    }

    /** Karşı taraf dosya göndermek istediğinde kullanıcıya sorar (en fazla 2 dk bekler). */
    fun askAccept(o: IncomingOffer): Boolean {
        pendingOffer.value = o
        HizliService.instance?.showOffer(o)
        val answered = o.latch.await(120, TimeUnit.SECONDS)
        if (pendingOffer.value === o) pendingOffer.value = null
        HizliService.instance?.cancelOffer()
        if (answered && o.accepted && o.always) Prefs.trust(o.senderId, o.senderName)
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
