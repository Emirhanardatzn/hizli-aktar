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

/** Uygulama kapalıyken de dosya alabilmek için arka planda çalışan servis. */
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

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, HizliService::class.java))
            } catch (e: Exception) {
                Log.w("HizliService", "start", e)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            notifySafe(NID_STATUS, statusNotification())
            handler.postDelayed(this, 1000)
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
                Hub.stopNetworking()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ACCEPT -> Hub.pendingOffer.value?.let { Hub.decide(it, true, false) }
            ACTION_REJECT -> Hub.pendingOffer.value?.let { Hub.decide(it, false, false) }
            else -> {
                goForeground()
                Hub.startNetworking()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        instance = null
        Hub.stopNetworking()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Arka plan durumu", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_OFFER, "Gelen dosya istekleri", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Tamamlanan aktarımlar", NotificationManager.IMPORTANCE_DEFAULT)
        )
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
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppPi())
            .addAction(0, "Kapat", servicePi(ACTION_STOP, 10))
        if (active.isEmpty()) {
            b.setContentTitle("HızlıAktar açık")
                .setContentText("Yakındaki cihazlardan dosya alabilirsin")
        } else {
            val total = active.sumOf { it.total }
            val done = active.sumOf { it.doneBytes }
            val speed = active.sumOf { it.speed() }
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            val what = if (active.any { it.incoming }) "Dosya alınıyor" else "Dosya gönderiliyor"
            b.setContentTitle("$what… %$pct")
                .setContentText("${fmtSize(done)} / ${fmtSize(total)} · ${fmtSpeed(speed)}")
                .setProgress(100, pct, false)
        }
        return b.build()
    }

    fun showOffer(o: IncomingOffer) {
        val n = NotificationCompat.Builder(this, CH_OFFER)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("${o.senderName} dosya göndermek istiyor")
            .setContentText("${o.files.size} dosya · ${fmtSize(o.total)}")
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
                t.success && t.incoming -> "📥 ${t.count} dosya alındı"
                t.success -> "📤 ${t.count} dosya gönderildi"
                t.incoming -> "Dosya alınamadı"
                else -> "Dosya gönderilemedi"
            }
            val text = if (t.success) {
                "${t.peerName} · ${fmtSize(t.total)} · ort. ${fmtSpeed(t.speed())}"
            } else {
                "${t.peerName}: ${t.error ?: "hata"}"
            }
            val pi = if (t.incoming && t.success) {
                PendingIntent.getActivity(
                    this, 20,
                    Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            } else openAppPi()
            val n = NotificationCompat.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            notifySafe(NID_DONE_BASE + t.id, n)
            notifySafe(NID_STATUS, statusNotification())
        }
    }

    private fun notifySafe(id: Int, n: Notification) {
        try {
            NotificationManagerCompat.from(this).notify(id, n)
        } catch (_: SecurityException) {
        }
    }
}
