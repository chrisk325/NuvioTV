package com.nuvio.tv.core.aiostreams.local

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
import android.util.Log

/**
 * Keeps the app's process, and with it AIOStreams, alive in the background while AIOStreams on
 * this device is on, as a hosted server would be: for torrents that seed, library downloads, and
 * clients on other devices. Declared only in the Full flavor's manifest.
 */
class LocalAioStreamsService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            Log.w(TAG, "could not run in the foreground", it)
            stopSelf()
        }
        return START_STICKY
    }

    companion object {
        private const val TAG = "LocalAioStreamsService"
        private const val CHANNEL_ID = "local_aiostreams"
        private const val NOTIFICATION_ID = 0x4A105

        /** No-op in builds whose manifest does not declare the service. */
        fun start(context: Context) {
            if (!declared(context)) return
            runCatching {
                val intent = Intent(context, LocalAioStreamsService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }.onFailure { Log.w(TAG, "not started; AIOStreams runs while the app is open", it) }
        }

        fun stop(context: Context) {
            if (!declared(context)) return
            runCatching { context.stopService(Intent(context, LocalAioStreamsService::class.java)) }
        }

        private fun declared(context: Context): Boolean = runCatching {
            context.packageManager.getServiceInfo(
                android.content.ComponentName(context, LocalAioStreamsService::class.java), 0
            )
        }.isSuccess

        private fun notification(context: Context): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "AIOStreams on this device", NotificationManager.IMPORTANCE_MIN)
                )
            }
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
            val content = launch?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION") Notification.Builder(context)
            }
            return builder
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle("AIOStreams is running")
                .setContentText("Serving streams from this device")
                .setOngoing(true)
                .setContentIntent(content)
                .build()
        }
    }
}
