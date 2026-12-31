package com.antigravity.app.acp

import android.content.Context
import com.antigravity.app.sandbox.Debian
import java.io.InputStream
import java.io.OutputStream

class ProcessTransport(
  private val context: Context,
  private val apiKey: String? = null,
  private val openRouterApiKey: String? = null,
  private val engine: String = "agy",
  private val cwd: String? = null
) : AcpTransport {
  private var process: Process? = null

  override val label: String get() = if (engine == "opencode") "native:opencode" else "local-debian:agy"

  override fun open(): Pair<InputStream, OutputStream> {
    val pb = if (engine == "opencode") {
      val hostCwd = Debian.hostWorkspacePath(context, cwd ?: "/root/project")
      val args = listOf(
        Debian.opencodePath(context).absolutePath,
        "acp",
        "--print-logs",
        "--cwd",
        hostCwd
      )
      Debian.opencodeProcess(context, args, hostCwd)
    } else {
      Debian.agyProcess(context, "exec /usr/local/bin/agy acp")
    }
    if (engine != "opencode" && !apiKey.isNullOrBlank()) {
      pb.environment()["GEMINI_API_KEY"] = apiKey
    }
    if (!openRouterApiKey.isNullOrBlank()) {
      pb.environment()["OPENROUTER_API_KEY"] = openRouterApiKey
    }
    pb.redirectErrorStream(false)
    val p = pb.start()
    process = p
    Thread({
      try {
        p.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
          if (line.isNotBlank()) android.util.Log.w("antigravity-agy", line)
        }
      } catch (_: Exception) {}
    }, "antigravity-agy-stderr").apply {
      isDaemon = true
      start()
    }
    return p.inputStream to p.outputStream
  }

  override fun close() {
    runCatching { process?.destroyForcibly() }
    process = null
  }
}
