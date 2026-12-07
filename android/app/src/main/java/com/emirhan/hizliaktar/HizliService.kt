package com.emirhan.hizliaktar

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Yalnızca "görünür" modu açıkken ya da bir aktarım sürerken çalışan servis.
 * Gerek kalmayınca kendini kapatır; boşken bildirimi saniyede bir yenilemez.
 */
class HizliService : Service() {
    companion object {
        private const val CH_STATUS = "status"
        private const val CH_OFFER = "offer"
        private const val CH_DONE = "done"
        private const val NID_STATUS = 1
        private const val NID_OFFER = 2
        private const val NID_DONE_BASE = 1000
        const val ACTION_STOP = "com.emirhan.hizliaktar.STOP"
        const val ACTION_ACCEPT = "com.emirhan.hizliaktar.ACCEPT"
        const val ACTION_REJECT = "com.emirhan.hizliaktar.REJECT"

        @Volatile var instance: HizliService? = null

        fun start(ctx: Context): Boolean = try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, HizliService::class.java))
            true
        } catch (e: Exception) {
            Log.w("HizliService", "start", e)
            false
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastText = ""
    private val ticker = object : Runnable {
        override fun run() {
            if (!Hub.needsBackground()) {
                stopNow()
                return
            }
            val n = statusNotification()
            notifySafe(NID_STATUS, n)
            handler.postDelayed(this, if (Hub.hasActiveTransfers()) 1000 else 20_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        createChannels()
        if (!goForeground()) {
            stopSelf()
            return
        }
        instance = this
        Hub.startNetworking()
        handler.post(ticker)
    }

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this, NID_STATUS, statusNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        true
    } catch (e: Exception) {
        Log.w("HizliService", "foreground", e)
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Hub.turnOffVisibility()
                stopNow()
                return START_NOT_STICKY
            }
            ACTION_ACCEPT -> Hub.pendingOffer.value?.let { Hub.decide(it, true, false) }
            ACTION_REJECT -> Hub.pendingOffer.value?.let { Hub.decide(it, false, false) }
            else -> {
                goForeground()
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }
        }
        return START_NOT_STICKY
    }

    fun stopNow() {
        handler.removeCallbacks(ticker)
        try { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        instance = null
        Hub.refresh()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Görünürlük ve ilerleme", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_OFFER, "Gelen dosya istekleri", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Tamamlanan aktarımlar", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openAppPi(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun servicePi(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code,
        Intent(this, HizliService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun statusNotification(): Notification {
        val active = Hub.transfers.value.filter { !it.finished }
        val b = NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_tile)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppPi())
        if (active.isEmpty() && ShareServer.state.value != null) {
            b.setContentTitle("QR ile paylaşım açık")
                .setContentText("Bitirmek için uygulamada \"Paylaşımı bitir\"e bas")
        } else if (active.isEmpty()) {
            val text = if (Prefs.alwaysVisible) "Yakındaki cihazlar sana dosya gönderebilir"
            else "${Hub.visibleMinutesLeft()} dakika sonra kendiliğinden kapanır"
            b.setContentTitle("HızlıAktar görünür")
                .setContentText(text)
                .addAction(0, "Görünmez ol", servicePi(ACTION_STOP, 10))
        } else {
            val total = active.sumOf { it.total }
            val done = active.sumOf { it.doneBytes }
            val speed = active.sumOf { it.speed() }
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            val what = if (active.any { it.incoming }) "Alınıyor" else "Gönderiliyor"
            b.setContentTitle("$what, %$pct")
                .setContentText("${fmtSize(done)} / ${fmtSize(total)}, ${fmtSpeed(speed)}")
                .setProgress(100, pct, false)
        }
        return b.build()
    }

    fun showOffer(o: IncomingOffer) {
        val n = NotificationCompat.Builder(this, CH_OFFER)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("${o.senderName} dosya göndermek istiyor")
            .setContentText("${o.files.size} dosya, ${fmtSize(o.total)}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openAppPi())
            .addAction(0, "Kabul et", servicePi(ACTION_ACCEPT, 11))
            .addAction(0, "Reddet", servicePi(ACTION_REJECT, 12))
            .build()
        notifySafe(NID_OFFER, n)
    }

    fun cancelOffer() {
        NotificationManagerCompat.from(this).cancel(NID_OFFER)
    }

    fun onTransferFinished(t: Transfer) {
        handler.post {
            val title = when {
                t.success && t.incoming -> "${t.count} dosya alındı"
                t.success -> "${t.count} dosya gönderildi"
                t.incoming -> "Dosyalar alınamadı"
                else -> "Dosyalar gönderilemedi"
            }
            val text = if (t.success) "${t.peerName}, ${fmtSize(t.total)}" else "${t.peerName}: ${t.error ?: "bağlantı koptu"}"
            val pi = if (t.incoming && t.success) {
                PendingIntent.getActivity(
                    this, 20,
                    Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            } else openAppPi()
            val n = NotificationCompat.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            notifySafe(NID_DONE_BASE + t.id, n)
        }
    }

    private fun notifySafe(id: Int, n: Notification) {
        try {
            NotificationManagerCompat.from(this).notify(id, n)
        } catch (_: SecurityException) {
        }
    }
}
