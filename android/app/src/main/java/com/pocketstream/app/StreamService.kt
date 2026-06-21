package com.pocketstream.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File

/**
 * Foreground service that hosts [StreamServer] so streaming survives screen-off.
 *
 * Started by [MainActivity] with the share folder, port, token and access URL as
 * extras. Resolves bundled ffmpeg/ffprobe (packaged as lib*.so in jniLibs, which the
 * installer extracts into an executable nativeLibraryDir) and hands their paths to
 * the server. If they're absent the server still runs — mkv/avi just become
 * download-only, exactly like the Node version without ffmpeg.
 */
class StreamService : Service() {

    private var server: StreamServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }

        val rootPath = intent.getStringExtra(EXTRA_ROOT) ?: run { stopSelf(); return START_NOT_STICKY }
        val port = intent.getIntExtra(EXTRA_PORT, 8080)
        val token = intent.getStringExtra(EXTRA_TOKEN) ?: ""
        val url = intent.getStringExtra(EXTRA_URL) ?: ""

        startForegroundWithNotification(url)

        if (server == null) {
            val (ff, fp) = resolveFfmpeg()
            server = StreamServer(applicationContext, File(rootPath), port, token, ff, fp).also {
                it.start()
            }
            isRunning = true
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { server?.stop() } catch (_: Exception) {}
        server = null
        isRunning = false
        super.onDestroy()
    }

    /** ffmpeg/ffprobe are shipped as lib*.so so they land in an executable dir. */
    private fun resolveFfmpeg(): Pair<String?, String?> {
        val dir = applicationInfo.nativeLibraryDir
        val ff = File(dir, "libffmpeg.so")
        val fp = File(dir, "libffprobe.so")
        val ffPath = if (ff.exists() && ff.canExecute()) ff.absolutePath else null
        val fpPath = if (fp.exists() && fp.canExecute()) fp.absolutePath else null
        return ffPath to fpPath
    }

    private fun startForegroundWithNotification(url: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "PocketStream server", NotificationManager.IMPORTANCE_LOW)
                        .apply { description = "Shows the server status while streaming" }
                )
            }
        }
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("📡 PocketStream is live")
            .setContentText(if (url.isNotEmpty()) "Open on PC: $url" else "Streaming over the LAN")
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (url.isNotEmpty()) "Open this on the locked PC:\n$url" else "Streaming over the LAN"))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setContentIntent(tap)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, 0)
        }
    }

    companion object {
        @Volatile var isRunning = false
        const val EXTRA_ROOT = "root"
        const val EXTRA_PORT = "port"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_URL = "url"
        private const val CHANNEL_ID = "pocketstream"
        private const val NOTIF_ID = 1
    }
}
