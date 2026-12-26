package dev.omnihub.thor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.storage.StorageManager
import dev.omnihub.thor.core.ShareServer
import dev.omnihub.thor.ui.MainActivity
import java.io.File

fun volumeDirs(context: Context): List<Pair<String, File>> =
    context.getSystemService(StorageManager::class.java).storageVolumes
        .filter { it.state == Environment.MEDIA_MOUNTED }
        .mapNotNull { v -> v.directory?.let { (if (v.isPrimary) "Internal" else v.getDescription(context) ?: "SD card") to it } }
        .ifEmpty { listOf("Internal" to Environment.getExternalStorageDirectory()) }

/** Keeps receiving while you use something else, until turned off. */
class ShareService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("share", "Receiving", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "share")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("OmniStorage is receiving")
            .setContentText("Your computer can send files and messages.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        server(this).start()
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "omnistorage:share").apply { acquire(4 * 3600_000L) }
            @Suppress("DEPRECATION")
            wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "omnistorage").apply { acquire() }
        }
        changed?.invoke()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance?.stop()
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        changed?.invoke()
    }

    companion object {
        private const val STOP = "stop"
        @Volatile private var instance: ShareServer? = null
        @Volatile var changed: (() -> Unit)? = null

        @Synchronized
        fun server(context: Context): ShareServer = instance ?: context.applicationContext.let { app ->
            ShareServer(
                roots = { volumeDirs(app).map { it.second.absolutePath } },
                inbox = { File(Environment.getExternalStorageDirectory(), "Download/OmniStorage") },
                page = { app.assets.open("share.html").use { it.readBytes() } },
                onChange = { changed?.invoke() },
            ).also { instance = it }
        }
    }
}
