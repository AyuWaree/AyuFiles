package com.ayuware.filemanager.service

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
import androidx.core.content.ContextCompat
import com.ayuware.filemanager.AyuFilesApp
import com.ayuware.filemanager.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FtpServerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndService()
            return START_NOT_STICKY
        }

        val app = application as AyuFilesApp
        val config = app.container.prefs.ftpServerConfig.value
        createNotificationChannel()
        val initialNotif = buildNotification("Запуск сервера...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initialNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, initialNotif)
        }

        app.container.ftpServer.start(config)

        collectJob?.cancel()
        collectJob = serviceScope.launch {
            app.container.ftpServer.state.collect { state ->
                if (!state.isRunning && state.error != null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else if (state.isRunning) {
                    val manager = getSystemService(NotificationManager::class.java)
                    val urls = if (state.httpUrl.isNotBlank()) {
                        "${state.serverUrl} • ${state.httpUrl}"
                    } else {
                        state.serverUrl
                    }
                    val rootPrefix = if (state.useRoot) "[ROOT] " else ""
                    manager.notify(
                        NOTIFICATION_ID,
                        buildNotification("$rootPrefix$urls • Клиентов: ${state.activeConnections}")
                    )
                }
            }
        }
        return START_STICKY
    }

    private fun stopServerAndService() {
        val app = application as AyuFilesApp
        app.container.ftpServer.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Встроенный Wi-Fi / ADB сервер",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Уведомление о работе локального FTP и HTTP стриминг-сервера"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FtpServerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("AyuFiles Wi-Fi / ADB сервер активен")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Остановить", stopIntent)
            .build()
    }

    override fun onDestroy() {
        runCatching { (application as AyuFilesApp).container.ftpServer.stop() }
        collectJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "ayufiles_ftp_server"
        private const val NOTIFICATION_ID = 4041
        const val ACTION_STOP = "com.ayuware.filemanager.STOP_FTP_SERVER"

        fun start(context: Context) {
            val intent = Intent(context, FtpServerService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FtpServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
