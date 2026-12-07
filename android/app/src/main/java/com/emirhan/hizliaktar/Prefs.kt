package com.emirhan.hizliaktar

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import java.util.UUID

object Prefs {
    private lateinit var sp: SharedPreferences
    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        appCtx = ctx.applicationContext
        sp = appCtx.getSharedPreferences("hizliaktar", Context.MODE_PRIVATE)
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

    fun isTrusted(id: String): Boolean = sp.getStringSet("trusted", emptySet())!!.contains(id)

    @Synchronized
    fun trust(id: String) {
        val s = HashSet(sp.getStringSet("trusted", emptySet())!!)
        s.add(id)
        sp.edit().putStringSet("trusted", s).apply()
    }

    var pairedPc: PairedPc?
        get() = PairedPc.fromJson(sp.getString("paired", null))
        set(v) = sp.edit().putString("paired", v?.toJson()).apply()
}
