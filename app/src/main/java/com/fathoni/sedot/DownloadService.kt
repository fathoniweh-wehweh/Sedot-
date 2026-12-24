package com.fathoni.sedot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class DownloadService : Service() {
    private val ui = Handler(Looper.getMainLooper())
    private val check = object : Runnable {
        override fun run() {
            if (Downloads.active()) ui.postDelayed(this, 2000) else stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("unduh", "Unduhan", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "unduh")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Sedot sedang mengunduh").build())
        ui.removeCallbacks(check)
        ui.postDelayed(check, 2000)
        return START_NOT_STICKY
    }
}
