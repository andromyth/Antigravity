package com.antigravity.app.util

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.method.LinkMovementMethod
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.antigravity.app.sandbox.Debian
import java.io.File

/**
 * Routes markdown links without ever exposing a `file://` URI through an
 * external Intent (which throws FileUriExposedException on Android 7+).
 * Web/mail/tel links open in the system app; local paths are read and shown
 * in an in-app dialog.
 */
object LinkHandler {
  private const val MAX_PREVIEW_CHARS = 512 * 1024

  fun open(context: Context, rawUrl: String) {
    val url = rawUrl.trim()
    if (url.isEmpty()) return
    val uri = runCatching { Uri.parse(url) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    when {
      scheme == "http" || scheme == "https" || scheme == "mailto" || scheme == "tel" -> {
        runCatching {
          context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure {
          Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
        }
      }
      scheme == "content" -> {
        runCatching {
          context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure {
          Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
        }
      }
      scheme == "file" || scheme == null || url.startsWith("/") -> {
        val file = resolveLocalFile(context, url)
        if (file != null) {
          showFile(context, file)
        } else {
          Toast.makeText(context, "File not found: ${displayPath(url)}", Toast.LENGTH_LONG).show()
        }
      }
      else -> Toast.makeText(context, "Unsupported link: $url", Toast.LENGTH_SHORT).show()
    }
  }

  private fun displayPath(rawUrl: String): String =
    if (rawUrl.startsWith("file://", ignoreCase = true)) {
      runCatching { Uri.parse(rawUrl).path }.getOrNull() ?: rawUrl
    } else {
      rawUrl
    }

  private fun resolveLocalFile(context: Context, rawUrl: String): File? {
    val raw = displayPath(rawUrl).trim()
    val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw).replace('\\', '/')
    val normalized = normalizeAbsolute(decoded) ?: return null
    val candidates = mutableListOf<File>()
    if (normalized == "/root/project" || normalized.startsWith("/root/project/")) {
      val projectsRoot = File(context.filesDir, "projects")
      val relative = normalized.removePrefix("/root/project").trimStart('/')
      candidates += if (relative.isEmpty()) projectsRoot else File(projectsRoot, relative)
    }
    candidates += File(Debian.rootfsDir(context), normalized.trimStart('/'))
    candidates += File(normalized)
    return candidates.firstOrNull { it.isFile }
  }

  private fun normalizeAbsolute(path: String): String? {
    if (!path.startsWith("/")) return null
    val parts = ArrayDeque<String>()
    for (segment in path.split('/')) {
      when (segment) {
        "", "." -> Unit
        ".." -> {
          if (parts.isEmpty()) return null
          parts.removeLast()
        }
        else -> parts.addLast(segment)
      }
    }
    return "/" + parts.joinToString("/")
  }

  private fun showFile(context: Context, file: File) {
    if (AppFileActions.isApk(file)) {
      AppFileActions.showApkSheet(context, file)
      return
    }
    val text = readPreview(file)
    if (text == null) {
      Toast.makeText(context, "Could not read ${file.name}", Toast.LENGTH_LONG).show()
      return
    }
    val density = context.resources.displayMetrics.density
    val pad = (16 * density).toInt()
    val isMarkdown = file.extension.lowercase() in setOf("md", "markdown", "mdown")
    val tv = TextView(context).apply {
      textSize = if (isMarkdown) 14f else 13f
      if (isMarkdown) {
        this.text = Markdown.toSpan(text)
        movementMethod = LinkMovementMethod.getInstance()
      } else {
        this.text = text
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
      }
      setPadding(pad, pad, pad, pad)
    }
    val scroll = ScrollView(context).apply {
      addView(
        tv,
        ViewGroup.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        )
      )
    }
    AlertDialog.Builder(context)
      .setTitle(file.name)
      .setView(scroll)
      .setPositiveButton("Close", null)
      .show()
  }

  private fun readPreview(file: File): String? = runCatching {
    if (file.length() <= MAX_PREVIEW_CHARS) {
      file.readText()
    } else {
      file.inputStream().bufferedReader().use { reader ->
        val buffer = CharArray(MAX_PREVIEW_CHARS)
        var total = 0
        while (total < buffer.size) {
          val read = reader.read(buffer, total, buffer.size - total)
          if (read < 0) break
          total += read
        }
        String(buffer, 0, total) + "\n\n… (truncated)"
      }
    }
  }.getOrNull()
}
