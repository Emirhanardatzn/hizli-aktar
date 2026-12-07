package com.emirhan.hizliaktar

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/** Makes the existing TCP listener discoverable through system DNS-SD. */
class LanService(ctx: Context) {
    private val manager = ctx.getSystemService(NsdManager::class.java)
    private var current: NsdManager.RegistrationListener? = null

    @Synchronized fun start() {
        if (current != null || manager == null) return
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                synchronized(this@LanService) { if (current === this) current = null }
                Log.w("HizliNsd", "registration: $error")
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w("HizliNsd", "unregistration: $error")
            }
        }
        val info = NsdServiceInfo().apply {
            serviceName = "HizliAktar-" + Prefs.deviceId.take(8)
            serviceType = "_hizliaktar._tcp."
            port = Proto.TCP_PORT
        }
        current = listener
        try { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
        catch (e: Exception) { current = null; Log.w("HizliNsd", "start", e) }
    }

    @Synchronized fun stop() {
        val listener = current ?: return
        current = null
        try { manager?.unregisterService(listener) } catch (e: Exception) { Log.w("HizliNsd", "stop", e) }
    }
}
