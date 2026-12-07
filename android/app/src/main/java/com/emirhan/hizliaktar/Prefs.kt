package com.emirhan.hizliaktar

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.util.UUID

object Prefs {
    private lateinit var sp: SharedPreferences
    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        appCtx = ctx.applicationContext
        sp = appCtx.getSharedPreferences("hizliaktar", Context.MODE_PRIVATE)
        migrateTrusted()
    }

    val deviceId: String
        get() {
            var id = sp.getString("id", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                sp.edit().putString("id", id).apply()
            }
            return id
        }

    var deviceName: String
        get() = sp.getString("name", null) ?: defaultName()
        set(v) = sp.edit().putString("name", v.trim().ifEmpty { defaultName() }).apply()

    private fun defaultName(): String {
        val n = try {
            Settings.Global.getString(appCtx.contentResolver, "device_name")
        } catch (e: Exception) {
            null
        }
        return if (n.isNullOrBlank()) Build.MODEL else n
    }

    // ── Cihazlarım: bunlardan gelen dosyalar sormadan alınır ──

    private fun trustedJson(): JSONObject = try {
        JSONObject(sp.getString("trustedMap", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    private fun migrateTrusted() {
        val old = sp.getStringSet("trusted", null) ?: return
        val j = trustedJson()
        old.forEach { if (!j.has(it)) j.put(it, "Cihaz") }
        sp.edit().putString("trustedMap", j.toString()).remove("trusted").apply()
    }

    fun isTrusted(id: String): Boolean = trustedJson().has(id)

    @Synchronized
    fun trust(id: String, name: String) {
        val j = trustedJson()
        j.put(id, name)
        sp.edit().putString("trustedMap", j.toString()).apply()
    }

    @Synchronized
    fun untrust(id: String) {
        val j = trustedJson()
        j.remove(id)
        sp.edit().putString("trustedMap", j.toString()).apply()
        setBond(id, null)
    }

    /** Listede adı bilinmeyen (eski sürümden kalan) cihazın adını güncelle. */
    fun refreshTrustedName(id: String, name: String) {
        val j = trustedJson()
        if (j.has(id) && j.optString(id) != name) {
            j.put(id, name)
            sp.edit().putString("trustedMap", j.toString()).apply()
        }
    }

    fun trustedDevices(): List<Pair<String, String>> {
        val j = trustedJson()
        return j.keys().asSequence().map { it to j.optString(it, "Cihaz") }.toList().sortedBy { it.second.lowercase() }
    }

    // ── Bağ sırları: "cihazım" olan cihazlarla şifreli kanalın ortak sırrı ──

    private fun jsonPref(key: String): JSONObject = try {
        JSONObject(sp.getString(key, "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    fun bondFor(id: String): ByteArray? = jsonPref("bonds").optString(id, "").takeIf { it.isNotEmpty() }?.let {
        try { Crypto.unb64(it) } catch (e: Exception) { null }
    }

    @Synchronized
    fun setBond(id: String, secret: ByteArray?) {
        val j = jsonPref("bonds")
        if (secret == null) j.remove(id) else j.put(id, Crypto.b64(secret))
        sp.edit().putString("bonds", j.toString()).apply()
    }

    // ── Yarım kalan (devam ettirilebilir) dosyalar: anahtar → MediaStore adresi ──

    fun partial(key: String): String? = jsonPref("partials").optString(key, "").ifEmpty { null }

    @Synchronized
    fun setPartial(key: String, uri: String?) {
        val j = jsonPref("partials")
        if (uri == null) j.remove(key) else j.put(key, uri)
        sp.edit().putString("partials", j.toString()).apply()
    }

    // ── Son görülen cihaz adresleri (açılışta hemen yoklanır) ──

    fun lastIps(): List<String> = (sp.getString("lastIps", "") ?: "").split(',').filter { it.isNotBlank() }

    @Synchronized
    fun rememberIp(ip: String) {
        val l = lastIps().toMutableList()
        if (l.firstOrNull() == ip) return
        l.remove(ip)
        l.add(0, ip)
        sp.edit().putString("lastIps", l.take(8).joinToString(",")).apply()
    }

    // ── Görünürlük ──

    var alwaysVisible: Boolean
        get() = sp.getBoolean("alwaysVisible", false)
        set(v) = sp.edit().putBoolean("alwaysVisible", v).apply()

    var visibleUntil: Long
        get() = sp.getLong("visibleUntil", 0L)
        set(v) = sp.edit().putLong("visibleUntil", v).apply()

    var pairedPc: PairedPc?
        get() = PairedPc.fromJson(sp.getString("paired", null))
        set(v) = sp.edit().putString("paired", v?.toJson()).apply()
}
