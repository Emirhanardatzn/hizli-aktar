package com.emirhan.hizliaktar

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow

data class DirectPeer(val address: String, val name: String, val marked: Boolean)

/** Nearby radios are candidates only. Trust and file acceptance still use the transfer protocol. */
@SuppressLint("MissingPermission")
object DirectDiscovery {
    val peers = MutableStateFlow<List<DirectPeer>>(emptyList())
    val status = MutableStateFlow("")
    private val handler = Handler(Looper.getMainLooper())
    private var channel: WifiP2pManager.Channel? = null
    private var manager: WifiP2pManager? = null
    private val signature = byteArrayOf(2, 0x48, 0x41, 1) + "HizliAktar/1".toByteArray()

    fun start(ctx: Context) {
        if (channel != null) return
        val mgr = ctx.getSystemService(WifiP2pManager::class.java) ?: return
        manager = mgr
        channel = mgr.initialize(ctx.applicationContext, Looper.getMainLooper()) { stop() }
        handler.post(scan)
    }

    fun stop() {
        handler.removeCallbacks(scan)
        val ch = channel
        channel = null
        manager = null
        try { ch?.close() } catch (_: Exception) {}
        peers.value = emptyList()
    }

    private fun marked(device: WifiP2pDevice): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return device.vendorElements.orEmpty().any { element ->
            val buffer = element.bytes.duplicate()
            element.id == 221 && buffer.remaining() == signature.size &&
                ByteArray(buffer.remaining()).also { buffer.get(it) }.contentEquals(signature)
        }
    }

    private val scan = object : Runnable {
        var nextDiscovery = 0L
        override fun run() {
            val mgr = manager ?: return
            val ch = channel ?: return
            try {
                if (!OfflineLink.isActive && Hub.discovery.peers.value.isEmpty()) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now >= nextDiscovery) {
                        nextDiscovery = now + 15000
                        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() { if (channel === ch) status.value = "" }
                            override fun onFailure(reason: Int) {
                                if (channel === ch) status.value = "Wi-Fi Direct araması başlatılamadı (kod $reason). Wi-Fi ve konum açık olmalı."
                            }
                        })
                    }
                    mgr.requestPeers(ch) { result ->
                        if (channel === ch) peers.value = result.deviceList
                            .filter { !it.deviceAddress.isNullOrBlank() && !it.deviceName.isNullOrBlank() }
                            .map { DirectPeer(it.deviceAddress, it.deviceName, marked(it)) }
                            .sortedWith(compareByDescending<DirectPeer> { it.marked }.thenBy { it.name })
                    }
                }
            } catch (e: Exception) { status.value = "Yakındaki cihaz araması: " + e.localizedMessage }
            handler.postDelayed(this, 3000)
        }
    }
}
