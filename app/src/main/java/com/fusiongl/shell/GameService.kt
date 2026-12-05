package com.fusiongl.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * 前台保活服务：
 *  1) 前台服务让系统以最高优先级对待游戏进程
 *  2) 持有 SCREEN_BRIGHT_WAKE_LOCK 防止屏幕熄灭（屏幕亮着无线调试就不会掉）
 *
 * 注意：这里**不**主动跳设置页——那会把正在运行的游戏顶到后台，
 * 触发 OPlus UserAwareMgr 杀进程。跳无线调试页由外部循环在游戏未运行时执行。
 * 不碰无障碍、不改任何系统设置。
 */
class GameService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startFg()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg()
        acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                @Suppress("DEPRECATION")
                wakeLock = pm?.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "FusionGL:keep"
                )?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire()
        } catch (_: Throwable) {
        }
    }

    private fun startFg() {
        val channel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("game_service", "游戏运行中", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
            "game_service"
        } else ""
        val notification: Notification = Notification.Builder(this, channel)
            .setContentTitle("FusionGL Shell")
            .setContentText("游戏运行中…")
            .setOngoing(true)
            .setPriority(Notification.PRIORITY_LOW)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, notification)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try { wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        super.onDestroy()
    }
}
