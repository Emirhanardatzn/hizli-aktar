package com.emirhan.hizliaktar

import android.content.Context
import android.os.Build
import java.io.PrintWriter
import java.io.StringWriter

/** Çökme olursa hata kaydını saklar; bir sonraki açılışta ekranda gösterilir. */
object Crash {
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val info = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "İş parçacığı: ${t.name}\n\n" + sw.toString().take(6000)
                app.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().putString("last", info).commit()
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun take(ctx: Context): String? {
        val sp = ctx.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val v = sp.getString("last", null) ?: return null
        sp.edit().remove("last").apply()
        return v
    }
}
