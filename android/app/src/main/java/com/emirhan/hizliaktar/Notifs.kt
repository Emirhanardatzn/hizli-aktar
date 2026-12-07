package com.emirhan.hizliaktar

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notifs {
    const val CH_STATUS = "status"
    const val CH_OFFER = "offer"
    const val CH_DONE = "done"
    private var textId = 5000

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Görünürlük ve ilerleme", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_OFFER, "Gelen dosya istekleri", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Tamamlanan aktarımlar", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun text(ctx: Context, sender: String, text: String, url: Boolean) {
        val intent = if (url) Intent(Intent.ACTION_VIEW, Uri.parse(text.trim()))
        else Intent(ctx, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            ctx, textId, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(if (url) "$sender bir link gönderdi" else "$sender bir yazı gönderdi, panoya kopyalandı")
            .setContentText(text.take(200))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1000)))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { NotificationManagerCompat.from(ctx).notify(textId++, n) } catch (_: SecurityException) {}
    }
}
