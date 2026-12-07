package com.emirhan.hizliaktar

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

/**
 * İnternetsiz mod: PC'nin açtığı Wi-Fi Direct ağına telefonu otomatik bağlar.
 * (Quick Share'in internet olmadan çalıştığı yöntemle aynı mantık.)
 */
object OfflineLink {
    val state = MutableStateFlow("")
    private var cb: ConnectivityManager.NetworkCallback? = null

    fun connect(ctx: Context, pc: PairedPc) {
        disconnect(ctx)
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
        val spec = WifiNetworkSpecifier.Builder()
            .setSsid(pc.ssid)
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
                state.value = "Bağlandı: ${pc.name}"
                Hub.discovery.restart()
                val gw = try {
                    cm.getLinkProperties(network)?.routes
                        ?.firstOrNull { it.isDefaultRoute && it.gateway != null }
                        ?.gateway?.hostAddress
                } catch (e: Exception) {
                    null
                }
                thread(isDaemon = true) {
                    Thread.sleep(800)
                    for (ip in listOfNotNull(gw, "192.168.137.1", "192.168.49.1").distinct()) {
                        if (Hub.discovery.probe(ip) != null) break
                    }
                }
            }

            override fun onUnavailable() {
                state.value = "Bağlanamadı. PC'de \"İnternetsiz mod\" açık mı?"
                cb = null
            }

            override fun onLost(network: Network) {
                cm.bindProcessToNetwork(null)
                state.value = "Bağlantı koptu"
                Hub.discovery.restart()
            }
        }
        cb = c
        state.value = "Bağlanıyor… (çıkan pencerede \"Bağlan\" de)"
        try {
            cm.requestNetwork(req, c, 60_000)
        } catch (e: Exception) {
            state.value = "Hata: ${e.message}"
            cb = null
        }
    }

    fun disconnect(ctx: Context) {
        val c = cb ?: return
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
        try { cm.unregisterNetworkCallback(c) } catch (_: Exception) {}
        cm.bindProcessToNetwork(null)
        cb = null
        state.value = ""
        Hub.discovery.restart()
    }

    val isActive: Boolean get() = cb != null
}
