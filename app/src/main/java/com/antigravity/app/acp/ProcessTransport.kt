package com.antigravity.app.acp

import android.content.Context
import com.antigravity.app.sandbox.Debian
import java.io.InputStream
import java.io.OutputStream

class ProcessTransport(
  private val context: Context,
  private val apiKey: String? = null,
  private val openRouterApiKey: String? = null
) : AcpTransport {
  private var process: Process? = null

  override val label: String get() = "local-debian:agy"

  override fun open(): Pair<InputStream, OutputStream> {
    val pb = Debian.guestProcess(context, "exec /usr/local/bin/agy acp")
    if (!apiKey.isNullOrBlank()) {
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
