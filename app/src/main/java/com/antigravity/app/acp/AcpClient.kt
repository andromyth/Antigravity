package com.antigravity.app.acp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AcpException(val code: Int, message: String) : Exception(message)

class AcpClient(private val transport: AcpTransport) {
  private lateinit var reader: BufferedReader
  private lateinit var writer: BufferedWriter
  private val writeLock = Any()
  private val nextId = AtomicInteger(1)
  private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
  private var readerJob: Job? = null

  @Volatile var onNotification: ((String, JSONObject) -> Unit)? = null
  @Volatile var onRequest: (suspend (Int, String, JSONObject) -> JSONObject?)? = null

  val endpoint: String get() = transport.label

  fun start(scope: CoroutineScope) {
    val (input, output) = transport.open()
    reader = BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8))
    writer = BufferedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8))
    readerJob = scope.launch(Dispatchers.IO) {
      while (true) {
        val line = try {
          reader.readLine()
        } catch (e: Exception) {
          break
        } ?: break
        if (line.isBlank()) continue
        val obj = try {
          JSONObject(line)
        } catch (e: Exception) {
          continue
        }
        dispatch(obj)
      }
      val error = AcpException(-32000, "ACP connection closed")
      pending.values.forEach { it.completeExceptionally(error) }
      pending.clear()
    }
  }

  private fun dispatch(obj: JSONObject) {
    val method = obj.optString("method", "")
    if (method.isNotEmpty()) {
      val params = obj.optJSONObject("params") ?: JSONObject()
      if (obj.has("id")) {
        val id = obj.getInt("id")
        val handler = onRequest
        if (handler == null) {
          sendError(id, -32601, "Method not supported: $method")
          return
        }
        Thread {
          try {
            val result = kotlinx.coroutines.runBlocking { handler(id, method, params) }
            if (result != null) sendResult(id, result) else sendError(id, -32601, "Method not supported: $method")
          } catch (e: Exception) {
            sendError(id, -32603, e.message ?: "Internal error")
          }
        }.start()
      } else {
        onNotification?.invoke(method, params)
      }
      return
    }
    if (!obj.has("id")) return
    val id = obj.optInt("id", -1)
    val deferred = pending.remove(id) ?: return
    if (obj.has("error")) {
      val error = obj.optJSONObject("error")
      deferred.completeExceptionally(
        AcpException(error?.optInt("code", -32000) ?: -32000, error?.optString("message") ?: "ACP error")
      )
    } else {
      deferred.complete(obj.optJSONObject("result") ?: JSONObject())
    }
  }

  suspend fun request(method: String, params: JSONObject, timeoutMs: Long = 30_000): JSONObject {
    val id = nextId.getAndIncrement()
    val deferred = CompletableDeferred<JSONObject>()
    pending[id] = deferred
    send(JSONObject().apply {
      put("jsonrpc", "2.0")
      put("id", id)
      put("method", method)
      put("params", params)
    })
    return try {
      if (timeoutMs > 0) withTimeout(timeoutMs) { deferred.await() } else deferred.await()
    } finally {
      pending.remove(id)
    }
  }

  fun notify(method: String, params: JSONObject) {
    send(JSONObject().apply {
      put("jsonrpc", "2.0")
      put("method", method)
      put("params", params)
    })
  }

  private fun sendResult(id: Int, result: JSONObject) {
    send(JSONObject().apply {
      put("jsonrpc", "2.0")
      put("id", id)
      put("result", result)
    })
  }

  private fun sendError(id: Int, code: Int, message: String) {
    send(JSONObject().apply {
      put("jsonrpc", "2.0")
      put("id", id)
      put("error", JSONObject().apply {
        put("code", code)
        put("message", message)
      })
    })
  }

  private fun send(obj: JSONObject) {
    synchronized(writeLock) {
      writer.write(obj.toString())
      writer.write("\n")
      writer.flush()
    }
  }

  fun close() {
    readerJob?.cancel()
    readerJob = null
    runCatching { writer.close() }
    transport.close()
    pending.values.forEach { it.cancel() }
    pending.clear()
  }
}
