package com.example.service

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
import com.example.MainActivity
import com.example.R
import com.example.util.Formatters

object TransferNotificationHelper {
    const val CHANNEL_ID = "beamdrop_transfers"
    const val NOTIFICATION_ID = 4102
    const val ACTION_CANCEL_TRANSFER = "com.example.ACTION_CANCEL_TRANSFER"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_desc)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    fun buildProgressNotification(
        context: Context,
        title: String,
        bytesTransferred: Long,
        totalBytes: Long,
        speedBytesPerSec: Long
    ): Notification {
        ensureChannel(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(context, TransferForegroundService::class.java).apply {
            action = ACTION_CANCEL_TRANSFER
        }
        val cancelPending = PendingIntent.getService(
            context,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val percent = if (totalBytes > 0L) {
            ((bytesTransferred.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else 0

        val contentLine = buildString {
            append("${Formatters.bytes(bytesTransferred)} / ${Formatters.bytes(totalBytes)}")
            append(" · $percent%")
            if (speedBytesPerSec > 0L) {
                append(" · ${Formatters.speed(speedBytesPerSec)}")
            }
        }

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(contentLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, totalBytes <= 0L)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.action_cancel),
                cancelPending
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }
}

class TransferForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TransferNotificationHelper.ACTION_CANCEL_TRANSFER -> {
                onCancelCallback?.invoke()
                stopSelfGracefully()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopSelfGracefully()
                return START_NOT_STICKY
            }
            ACTION_UPDATE, ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
                val transferred = intent.getLongExtra(EXTRA_BYTES, 0L)
                val total = intent.getLongExtra(EXTRA_TOTAL, 0L)
                val speed = intent.getLongExtra(EXTRA_SPEED, 0L)

                val notification = TransferNotificationHelper.buildProgressNotification(
                    context = this,
                    title = title,
                    bytesTransferred = transferred,
                    totalBytes = total,
                    speedBytesPerSec = speed
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else {
                        0
                    }
                    runCatching {
                        startForeground(
                            TransferNotificationHelper.NOTIFICATION_ID,
                            notification,
                            fgsType
                        )
                    }.onFailure {
                        startForeground(TransferNotificationHelper.NOTIFICATION_ID, notification)
                    }
                } else {
                    startForeground(TransferNotificationHelper.NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSelfGracefully() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val ACTION_START = "com.example.TRANSFER_FGS_START"
        const val ACTION_UPDATE = "com.example.TRANSFER_FGS_UPDATE"
        const val ACTION_STOP = "com.example.TRANSFER_FGS_STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_BYTES = "extra_bytes"
        const val EXTRA_TOTAL = "extra_total"
        const val EXTRA_SPEED = "extra_speed"

        @Volatile
        var onCancelCallback: (() -> Unit)? = null

        fun updateProgress(
            context: Context,
            title: String,
            bytesTransferred: Long,
            totalBytes: Long,
            speedBytesPerSec: Long
        ) {
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_BYTES, bytesTransferred)
                putExtra(EXTRA_TOTAL, totalBytes)
                putExtra(EXTRA_SPEED, speedBytesPerSec)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, TransferForegroundService::class.java))
            }
        }
    }
}
