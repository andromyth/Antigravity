package com.antigravity.app.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Relaunch the background service after a reboot when the user has opted in.
 * The foreground notification remains the visible anchor for the feature.
 */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    val action = intent?.action ?: return
    if (action != Intent.ACTION_BOOT_COMPLETED &&
      action != "android.intent.action.QUICKBOOT_POWERON"
    ) return
    if (BackgroundRunner.isEnabled(context)) BackgroundRunner.start(context)
  }
}
