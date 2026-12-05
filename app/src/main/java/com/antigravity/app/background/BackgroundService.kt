package com.antigravity.app.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import com.antigravity.app.HomeActivity

/**
 * Foreground service that keeps the Antigravity process alive while the user
 * is on another app or the screen is off. The ACP agent, the Debian sandbox
 * and the in-app network proxy all live in this process, so raising its
 * importance (and holding a partial wake lock) is what makes long agent runs
 * survive backgrounding instead of being frozen or killed.
 */
class BackgroundService : Service() {
  companion object {
    const val ACTION_STOP = "com.antigravity.app.background.STOP"
    private const val CHANNEL_ID = "background_run"
    private const val NOTIFICATION_ID = 4201

    @Volatile
    var isRunning: Boolean = false
      private set
  }

  private var wakeLock: PowerManager.WakeLock? = null

  override fun onCreate() {
    super.onCreate()
    isRunning = true
    createChannel()
    startForegroundCompat(buildNotification("Agent is running in the background"))
    acquireWakeLock()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      BackgroundRunner.setEnabled(this, false)
      stopSelf()
      return START_NOT_STICKY
    }
    startForegroundCompat(buildNotification("Agent is running in the background"))
    acquireWakeLock()
    return START_STICKY
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    // A swipe-away should not silently end the run. START_STICKY plus this
    // re-post keeps the notification anchored to the still-wanted service.
    if (BackgroundRunner.isEnabled(this)) {
      try {
        startForegroundCompat(buildNotification("Agent is running in the background"))
      } catch (_: Exception) {
      }
    }
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    releaseWakeLock()
    isRunning = false
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun startForegroundCompat(notification: Notification) {
    when {
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
        startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
        startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
      else -> startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun createChannel() {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        "Background agent",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        description =
          "Keeps Antigravity and its agent running when the screen is off or the app is in the background."
        setShowBadge(false)
      }
      nm.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(text: String): Notification {
    val open = PendingIntent.getActivity(
      this,
      0,
      Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val stop = PendingIntent.getService(
      this,
      1,
      Intent(this, BackgroundService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val builder = Notification.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.stat_notify_sync)
      .setContentTitle("Antigravity")
      .setContentText(text)
      .setContentIntent(open)
      .setOngoing(true)
      .setCategory(Notification.CATEGORY_SERVICE)
      .addAction(Notification.Action.Builder(null, "Stop", stop).build())

    if (!BackgroundRunner.isIgnoringBatteryOptimizations(this)) {
      val battery = PendingIntent.getActivity(
        this,
        2,
        Intent(
          Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
          Uri.parse("package:$packageName")
        ),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
      )
      builder.addAction(
        Notification.Action.Builder(null, "Allow background", battery).build()
      )
    }
    return builder.build()
  }

  private fun acquireWakeLock() {
    if (wakeLock != null) return
    try {
      val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock = pm.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "antigravity:background"
      ).apply {
        setReferenceCounted(false)
        acquire()
      }
    } catch (_: Exception) {
    }
  }

  private fun releaseWakeLock() {
    try {
      wakeLock?.release()
    } catch (_: Exception) {
    }
    wakeLock = null
  }
}
