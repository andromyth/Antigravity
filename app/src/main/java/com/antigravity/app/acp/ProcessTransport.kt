package com.antigravity.app.acp

import android.content.Context
import com.antigravity.app.sandbox.Debian
import java.io.InputStream
import java.io.OutputStream

class ProcessTransport(
  private val context: Context,
  private val apiKey: String? = null,
  private val openRouterApiKey: String? = null,
  private val engine: String = "agy"
) : AcpTransport {
  private var process: Process? = null

  override val label: String get() = if (engine == "opencode") "local-debian:opencode" else "local-debian:agy"

  override fun open(): Pair<InputStream, OutputStream> {
    val command = if (engine == "opencode") {
      "exec /usr/local/bin/opencode --print-logs acp"
    } else {
      "exec /usr/local/bin/agy acp"
    }
    val pb = if (engine == "opencode") Debian.guestProcess(context, command) else Debian.agyProcess(context, command)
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
        val err = p.errorStream.readBytes().toString(Charsets.UTF_8)
        if (err.isNotBlank()) android.util.Log.w("antigravity-agy", err)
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
