package com.agentide.runtime.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Foreground service that keeps the app process alive while a
 * terminal or agent session is active (Phase 12).
 *
 * The OS may kill a backgrounded app at any time; a foreground
 * service with a visible notification is the platform's mechanism
 * for "the user has live sessions, don't kill me". The service
 * itself does no work — it only holds the foreground state while
 * [RuntimeServiceController]'s reference count is above zero.
 * Declared in the manifest with `foregroundServiceType="dataSync"`.
 */
class RuntimeService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startForeground(NOTIFICATION_ID, buildNotification())
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        // If the system kills the service, don't restart it: the
        // controller re-acquires it when a session is (re)started,
        // and a stale foreground service would lie about live work.
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "AgentIDE runtime",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps terminal and agent sessions alive while they run."
            },
        )
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("AgentIDE runtime running")
            .setContentText("A terminal or agent session is active.")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.agentide.runtime.manager.ACTION_START"
        const val ACTION_STOP = "com.agentide.runtime.manager.ACTION_STOP"
        private const val CHANNEL_ID = "agentide_runtime"
        private const val NOTIFICATION_ID = 1
    }
}

/**
 * Reference-counted owner of [RuntimeService] (Phase 12).
 *
 * Terminal and agent sessions `acquire()` when they start and
 * `release()` when they end. The service runs exactly while at
 * least one session is live; the count going to zero stops it.
 * Calls are safe from any thread.
 */
@Singleton
class RuntimeServiceController @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
) {

    private val refCount = AtomicInteger(0)

    fun acquire() {
        if (refCount.incrementAndGet() == 1) {
            val intent = Intent(context, RuntimeService::class.java)
                .setAction(RuntimeService.ACTION_START)
            // Foreground starts from the background are restricted on
            // newer Android: a failed start must not crash the app —
            // the session still works, it is just not protected from
            // being killed while backgrounded.
            // startForegroundService needs API 26; below that, a
            // plain startService reaches the same onStartCommand,
            // which calls startForeground itself.
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    @Suppress("DEPRECATION")
                    context.startService(intent)
                }
            }
        }
    }

    fun release() {
        val remaining = refCount.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0) {
            val intent = Intent(context, RuntimeService::class.java)
                .setAction(RuntimeService.ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
