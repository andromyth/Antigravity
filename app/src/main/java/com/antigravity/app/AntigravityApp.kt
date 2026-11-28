package com.antigravity.app

import android.app.Application
import android.util.Log
import java.io.File

class AntigravityApp : Application() {
  override fun onCreate() {
    super.onCreate()
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
      try {
        val chain = generateSequence(error as Throwable?) { it.cause }
          .joinToString("\n\nCaused by: ") { it.stackTraceToString() }
        File(filesDir, "last_crash.txt").writeText(chain)
        Log.e("Antigravity", "FATAL", error)
      } catch (_: Throwable) {
      }
      previous?.uncaughtException(thread, error)
    }
  }
}
