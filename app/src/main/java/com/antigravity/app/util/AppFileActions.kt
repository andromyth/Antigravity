package com.antigravity.app.util

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.antigravity.app.R
import com.antigravity.app.ui.AppSheet
import java.io.File
import java.net.URLConnection
import java.util.Locale

/**
 * In-app actions for files produced by the agent. APKs can be installed through
 * the system package installer or copied to the public Downloads folder without
 * leaving the app or exposing a `file://` URI.
 */
object AppFileActions {
  const val APK_MIME = "application/vnd.android.package-archive"
  private const val STORAGE_PERMISSION_REQUEST = 4107

  fun isApk(file: File): Boolean = file.name.endsWith(".apk", ignoreCase = true)

  fun showApkSheet(context: Context, file: File) {
    val activity = context.findActivity()
    if (activity == null) {
      installApk(context, file)
      return
    }
    AppSheet.show(activity, file.name, "${formatSize(file.length())} · APK package")
      ?.msg(file.absolutePath)
      ?.row("⬇", "Install APK", "Open the Android package installer", activity.getColor(R.color.primary)) {
        installApk(activity, file)
      }
      ?.row("⤓", "Download to device", "Save a copy in the Downloads folder", activity.getColor(R.color.primary)) {
        saveToDownloads(activity, file)
      }
      ?.pill("Close", AppSheet.QUIET)
  }

  fun installApk(context: Context, file: File) {
    if (!file.isFile) {
      Toast.makeText(context, "APK not found", Toast.LENGTH_LONG).show()
      return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      Toast.makeText(
        context,
        "Allow \"Install unknown apps\" for Antigravity, then tap Install again",
        Toast.LENGTH_LONG
      ).show()
      runCatching {
        val intent = Intent(
          Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
          Uri.parse("package:${context.packageName}")
        )
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
      }.onFailure {
        Toast.makeText(context, "Could not open install permission settings", Toast.LENGTH_LONG).show()
      }
      return
    }
    val uri = runCatching {
      FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
    if (uri == null) {
      Toast.makeText(context, "Could not share ${file.name} with the installer", Toast.LENGTH_LONG).show()
      return
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, APK_MIME)
      clipData = ClipData.newRawUri(file.name, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
      Toast.makeText(context, "No package installer available", Toast.LENGTH_LONG).show()
    }
  }

  fun saveToDownloads(context: Context, file: File) {
    if (!file.isFile) {
      Toast.makeText(context, "File not found", Toast.LENGTH_LONG).show()
      return
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      val activity = context.findActivity()
      if (activity != null) {
        ActivityCompat.requestPermissions(
          activity,
          arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
          STORAGE_PERMISSION_REQUEST
        )
      }
      Toast.makeText(context, "Allow storage access, then tap Download again", Toast.LENGTH_LONG).show()
      return
    }
    runCatching { copyToDownloads(context, file) }
      .onSuccess {
        Toast.makeText(context, "Saved ${file.name} to Downloads", Toast.LENGTH_LONG).show()
      }
      .onFailure {
        Toast.makeText(
          context,
          "Download failed: ${it.message ?: "unknown error"}",
          Toast.LENGTH_LONG
        ).show()
      }
  }

  private fun copyToDownloads(context: Context, file: File) {
    val mime = mimeFor(file)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val resolver = context.contentResolver
      val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
      }
      val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("could not create download entry")
      try {
        resolver.openOutputStream(uri)?.use { out ->
          file.inputStream().use { it.copyTo(out) }
        } ?: throw IllegalStateException("could not open download stream")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
      } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
      }
    } else {
      val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
      if (!dir.exists() && !dir.mkdirs()) {
        throw IllegalStateException("could not create Downloads folder")
      }
      val dest = uniqueFile(dir, file.name)
      file.inputStream().use { ins -> dest.outputStream().use { outs -> ins.copyTo(outs) } }
      MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mime), null)
    }
  }

  private fun uniqueFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 1
    while (candidate.exists()) {
      candidate = File(dir, "$base ($i)$ext")
      i++
    }
    return candidate
  }

  private fun mimeFor(file: File): String =
    if (isApk(file)) APK_MIME
    else URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"

  private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
  }

  private fun Context.findActivity(): Activity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
      if (ctx is Activity) return ctx
      ctx = ctx.baseContext
    }
    return null
  }
}
