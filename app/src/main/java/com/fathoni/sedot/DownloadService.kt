package com.fathoni.sedot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/** Menjaga proses tetap hidup saat mengunduh dan menampilkan notifikasi progres. */
class DownloadService : Service() {
    private val h = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            val active = activeItems()
            if (active.isEmpty()) {
                stopForeground(true)
                stopSelf()
                return
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(1, build(active))
            h.postDelayed(this, 1000)
        }
    }

    private fun activeItems() =
        Downloads.items.filter { it.state == St.RUNNING || it.state == St.QUEUED }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("dl", "Unduhan", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(1, build(activeItems()))
        h.removeCallbacks(tick)
        h.postDelayed(tick, 1000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun build(active: List<Item>): Notification {
        val first = active.firstOrNull()
        val pct = if (first != null && first.total > 0) (first.done.get() * 100 / first.total).toInt() else -1
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, "dl")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Sedot • ${active.size} unduhan")
            .setContentText(first?.baseName ?: "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
        if (pct >= 0) b.setProgress(100, pct, false) else b.setProgress(0, 0, true)
        return b.build()
    }
}
