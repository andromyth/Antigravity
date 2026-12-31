package com.antigravity.app.ui

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Keeps activity layouts clear of system bars, display cutouts, and the IME
 * when Android enforces edge-to-edge rendering (targetSdk 35+ / Android 15+).
 */
object SystemBars {
  fun apply(activity: Activity) {
    val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
    val root = content.getChildAt(0) ?: return
    WindowCompat.setDecorFitsSystemWindows(activity.window, false)
    val isDark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
      Configuration.UI_MODE_NIGHT_YES
    WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
      isAppearanceLightStatusBars = !isDark
      isAppearanceLightNavigationBars = !isDark
    }
    applyInsetsPadding(root, applyTop = true)
  }

  fun applyInsetsPadding(view: View, applyTop: Boolean = true) {
    val baseL = view.paddingLeft
    val baseT = view.paddingTop
    val baseR = view.paddingRight
    val baseB = view.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
      val bars = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or
          WindowInsetsCompat.Type.displayCutout() or
          WindowInsetsCompat.Type.ime()
      )
      v.setPadding(
        baseL + bars.left,
        baseT + if (applyTop) bars.top else 0,
        baseR + bars.right,
        baseB + bars.bottom
      )
      insets
    }
    ViewCompat.requestApplyInsets(view)
  }
}
