package com.emirhan.hizliaktar

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Hızlı ayarlar panelindeki HızlıAktar kutucuğu (Quick Share kutucuğu gibi).
 * Dokun: 10 dakika görünür ol / görünmez ol. Basılı tut: uygulamayı aç.
 */
class HizliTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        Hub.init(applicationContext)
        update()
    }

    override fun onClick() {
        super.onClick()
        Hub.init(applicationContext)
        if (Hub.isVisible()) {
            Hub.turnOffVisibility()
        } else {
            Prefs.visibleUntil = System.currentTimeMillis() + 10 * 60_000L
            val started = HizliService.instance != null || HizliService.start(applicationContext)
            if (!started) {
                // Sistem arka plandan başlatmaya izin vermediyse uygulamayı aç, o başlatsın
                openApp()
            }
            Hub.refresh()
        }
        update()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun update() {
        val t = qsTile ?: return
        val vis = Hub.isVisible()
        t.state = if (vis) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "HızlıAktar"
        if (Build.VERSION.SDK_INT >= 29) {
            t.subtitle = when {
                Prefs.alwaysVisible -> "Hep görünür"
                vis -> "${Hub.visibleMinutesLeft()} dk görünür"
                else -> "Görünmez"
            }
        }
        t.updateTile()
    }
}
