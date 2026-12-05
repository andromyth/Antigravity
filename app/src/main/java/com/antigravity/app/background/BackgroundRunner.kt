package com.antigravity.app.background

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Central entry point for the opt-in "keep running in the background" feature.
 *
 * The preference is persisted here so a boot receiver, the ACP screen and the
 * home deck all agree on whether the foreground service should be alive.
 */
object BackgroundRunner {
  private const val PREFS = "background_settings"
  private const val KEY_ENABLED = "enabled"

  fun isEnabled(context: Context): Boolean =
    prefs(context).getBoolean(KEY_ENABLED, false)

  fun setEnabled(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    if (enabled) start(context) else stop(context)
  }

  fun start(context: Context) {
    try {
      ContextCompat.startForegroundService(
        context,
        Intent(context, BackgroundService::class.java)
      )
    } catch (_: Exception) {
      // The OS can refuse a background start (for example during Doze). The
      // boot receiver and the next foreground visit will try again.
    }
  }

  fun stop(context: Context) {
    try {
      context.stopService(Intent(context, BackgroundService::class.java))
    } catch (_: Exception) {
    }
  }

  /** Start the service only when the user has opted in. Safe from any screen. */
  fun ensureRunning(context: Context) {
    if (isEnabled(context)) start(context)
  }

  fun isServiceRunning(): Boolean = BackgroundService.isRunning

  fun hasNotificationPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
    } else {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.areNotificationsEnabled() ?: true
    }

  fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
  }

  /**
   * Ask the system for the battery-optimization exemption. This is the
   * permission that lets the foreground service survive Doze/OEM killers.
   */
  fun requestBatteryExemption(context: Context) {
    if (isIgnoringBatteryOptimizations(context)) return
    try {
      context.startActivity(
        Intent(
          Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
          Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
    } catch (_: Exception) {
      try {
        context.startActivity(
          Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
      } catch (_: Exception) {
      }
    }
  }

  fun status(context: Context): String {
    if (!isEnabled(context)) return "off"
    val parts = mutableListOf(
      if (isServiceRunning()) "service running" else "service starting"
    )
    if (!hasNotificationPermission(context)) parts.add("notifications blocked")
    if (!isIgnoringBatteryOptimizations(context)) parts.add("battery optimized")
    return parts.joinToString(" · ")
  }

  private fun prefs(context: Context) =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
