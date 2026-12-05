package com.fusiongl.shell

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
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews

/**
 * 下载前台服务：通知栏显示进度 + 速度，保证切到后台/锁屏时下载不被系统杀掉。
 *
 * 通过 Intent 传进度：action=update, name, done, total, speed, pct, finished
 */
class DownloadService : Service() {

    companion object {
        const val CHANNEL = "fgl_download"
        const val NOTIF_ID = 2001
        const val ACTION_START = "start"
        const val ACTION_UPDATE = "update"
        const val ACTION_FINISH = "finish"

        fun start(context: Context) {
            val i = Intent(context, DownloadService::class.java).setAction(ACTION_START)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else context.startService(i)
            } catch (_: Throwable) {}
        }

        fun update(context: Context, name: String, done: Long, total: Long, speedBps: Long, pct: Int) {
            val i = Intent(context, DownloadService::class.java).setAction(ACTION_UPDATE).apply {
                putExtra("name", name); putExtra("done", done); putExtra("total", total)
                putExtra("speed", speedBps); putExtra("pct", pct)
            }
            try { context.startService(i) } catch (_: Throwable) {}
        }

        fun stop(context: Context) {
            val i = Intent(context, DownloadService::class.java).setAction("stop")
            try { context.startService(i) } catch (_: Throwable) {}
        }

        fun updatePause(paused: Boolean) {
            // 暂停状态只影响速度显示，进度通知照常
        }

        fun finish(context: Context, name: String, ok: Boolean) {
            val i = Intent(context, DownloadService::class.java).setAction(ACTION_FINISH).apply {
                putExtra("name", name); putExtra("ok", ok)
            }
            try { context.startService(i) } catch (_: Throwable) {}
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var currentName = "下载中"
    private var currentDone = 0L
    private var currentTotal = 0L
    private var currentSpeed = 0L
    private var currentPct = 0
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    /** 保活：CPU WakeLock，防止锁屏后下载被冻结 */
    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            wakeLock = pm?.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK, "FusionGL:download"
            )?.apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L) // 最多 1 小时，防忘记释放
            }
        } catch (_: Throwable) {}
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                acquireWakeLock()
                startFg()
            }
            ACTION_UPDATE -> {
                currentName = intent.getStringExtra("name") ?: currentName
                currentDone = intent.getLongExtra("done", currentDone)
                currentTotal = intent.getLongExtra("total", currentTotal)
                currentSpeed = intent.getLongExtra("speed", currentSpeed)
                currentPct = intent.getIntExtra("pct", currentPct)
                startFg()
            }
            "stop" -> {
                releaseWakeLock()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_FINISH -> {
                currentName = intent.getStringExtra("name") ?: currentName
                val ok = intent.getBooleanExtra("ok", true)
                val nm = getSystemService(NotificationManager::class.java)
                val n = buildNotification(
                    if (ok) "✅ 下载完成: $currentName" else "❌ 下载失败: $currentName",
                    "已保存到 Download", 100, 0, true)
                nm.notify(NOTIF_ID, n)
                // 延迟停止前台服务
                handler.postDelayed({ releaseWakeLock(); stopSelf() }, 3000)
            }
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "下载进度", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun startFg() {
        val n = buildNotification("下载中 · $currentName", "$currentPct%  ·  ${fmtSpeed(currentSpeed)}", currentPct, currentDone, false)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (_: Throwable) {}
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps >= 1024 * 1024 -> String.format("%.1f MB/s", bps / 1048576.0)
        bps >= 1024 -> String.format("%.0f KB/s", bps / 1024.0)
        else -> "$bps B/s"
    }

    @Suppress("Deprecation")
    private fun buildNotification(title: String, text: String, pct: Int, done: Long, finished: Boolean): Notification {
        // 点击通知 → 进入下载页
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, LauncherActivity::class.java).apply {
                putExtra("goto_download", true)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pi)
            .setOngoing(!finished)
            .setProgress(100, pct, false)
            .setOnlyAlertOnce(true)
            .build()
    }
}
