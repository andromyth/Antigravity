package com.antigravity.app.acp

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class AcpChoice(val value: String, val name: String)

data class AcpOption(
  val id: String,
  val name: String,
  val category: String?,
  var current: String,
  val choices: List<AcpChoice>
)

data class AcpSession(
  val id: String,
  val options: List<AcpOption>,
  val models: List<AcpChoice>,
  val currentModel: String?,
  val modes: List<AcpChoice>,
  val currentMode: String?
)

data class AcpConfig(
  val host: String,
  val port: Int,
  val apiKey: String?,
  val cwd: String,
  val model: String?,
  val mode: String?,
  val localDebian: Boolean = false,
  val resumeSessionId: String? = null
)

sealed class AcpEvent {
  data class Ready(val session: AcpSession, val authMethods: List<String>) : AcpEvent()
  data class AgentText(val text: String) : AcpEvent()
  data class AgentThought(val text: String) : AcpEvent()
  data class ToolCall(
    val id: String,
    val title: String,
    val name: String?,
    val kind: String?,
    val status: String?,
    val detail: String?
  ) : AcpEvent()
  data class ToolUpdate(val id: String, val status: String?, val detail: String?) : AcpEvent()
  data class Plan(val entries: List<String>) : AcpEvent()
  data class Usage(val used: Long, val size: Long, val cost: String?) : AcpEvent()
  data class Notice(val severity: String, val title: String, val description: String?) : AcpEvent()
  data class ModeChanged(val modeId: String) : AcpEvent()
  data class OptionsChanged(val options: List<AcpOption>) : AcpEvent()
  data class PromptDone(val stopReason: String) : AcpEvent()
  data class Error(val message: String) : AcpEvent()
}

class AcpEngine {
  private var client: AcpClient? = null
  private var onEvent: ((AcpEvent) -> Unit)? = null
  private var onPermission: (suspend (JSONObject) -> JSONObject)? = null

  var session: AcpSession? = null
    private set

  val endpoint: String get() = client?.endpoint ?: "not connected"

  suspend fun connect(
    context: Context,
    config: AcpConfig,
    scope: CoroutineScope,
    onEvent: (AcpEvent) -> Unit,
    onPermission: suspend (JSONObject) -> JSONObject
  ): AcpSession = withContext(Dispatchers.IO) {
    close()
    this@AcpEngine.onEvent = onEvent
    this@AcpEngine.onPermission = onPermission

    val transport: AcpTransport = if (config.localDebian) {
      ProcessTransport(context)
    } else {
      SocketTransport(config.host, config.port)
    }
    val c = AcpClient(transport)
    client = c
    c.onNotification = { method, params -> handleNotification(method, params) }
    c.onRequest = { _, method, params ->
      when (method) {
        "session/request_permission" -> onPermission(params)
        else -> null
      }
    }
    c.start(scope)

    val init = c.request("initialize", JSONObject().apply {
      put("protocolVersion", 1)
      put("clientCapabilities", JSONObject().apply {
        put("fs", JSONObject().apply {
          put("readTextFile", false)
          put("writeTextFile", false)
        })
        put("terminal", false)
      })
      put("clientInfo", JSONObject().apply {
        put("name", "Antigravity Android")
        put("version", "1.1.0")
      })
    })

    val authMethods = mutableListOf<String>()
    init.optJSONArray("authMethods")?.let { arr ->
      for (i in 0 until arr.length()) {
        arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let { authMethods.add(it) }
      }
    }

    if (!config.apiKey.isNullOrBlank() && authMethods.contains("gemini-api-key")) {
      runCatching {
        c.request("authenticate", JSONObject().apply {
          put("methodId", "gemini-api-key")
          put("_meta", JSONObject().put("apiKey", config.apiKey))
        })
      }
    }

    val parsed = openOrResumeSession(c, config.cwd, config.resumeSessionId)
    session = parsed

    if (!config.model.isNullOrBlank()) {
      runCatching { setOptionInternal("model", config.model) }
    }
    if (!config.mode.isNullOrBlank()) {
      runCatching { setOptionInternal("mode", config.mode) }
    }

    val ready = session ?: parsed
    onEvent(AcpEvent.Ready(ready, authMethods))
    ready
  }

  suspend fun switchSession(cwd: String, resumeSessionId: String? = null): AcpSession = withContext(Dispatchers.IO) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val prevModel = session?.currentModel
    val prevMode = session?.currentMode
    val parsed = openOrResumeSession(c, cwd, resumeSessionId)
    session = parsed
    if (!prevModel.isNullOrBlank()) runCatching { setOptionInternal("model", prevModel) }
    if (!prevMode.isNullOrBlank()) runCatching { setOptionInternal("mode", prevMode) }
    val ready = session ?: parsed
    onEvent?.invoke(AcpEvent.Ready(ready, emptyList()))
    ready
  }

  private suspend fun openOrResumeSession(c: AcpClient, cwd: String, resumeSessionId: String?): AcpSession {
    if (!resumeSessionId.isNullOrBlank()) {
      val loaded = runCatching {
        c.request("session/load", JSONObject().apply {
          put("sessionId", resumeSessionId)
          put("cwd", cwd)
          put("mcpServers", JSONArray())
        }, 15_000)
      }.getOrNull()
      if (loaded != null && loaded.optString("sessionId").isNotBlank()) {
        return parseSession(loaded)
      }
    }
    val created = c.request("session/new", JSONObject().apply {
      put("cwd", cwd)
      put("mcpServers", JSONArray())
    }, 60_000)
    return parseSession(created)
  }

  suspend fun prompt(text: String) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val s = session ?: throw AcpException(-32000, "No session")
    try {
      val result = c.request("session/prompt", JSONObject().apply {
        put("sessionId", s.id)
        put("prompt", JSONArray().apply {
          put(JSONObject().apply {
            put("type", "text")
            put("text", text)
          })
        })
      }, 0)
      onEvent?.invoke(AcpEvent.PromptDone(result.optString("stopReason", "end_turn")))
    } catch (e: AcpException) {
      onEvent?.invoke(AcpEvent.Error(e.message ?: "Prompt failed"))
    }
  }

  fun cancel() {
    val c = client ?: return
    val s = session ?: return
    runCatching {
      c.notify("session/cancel", JSONObject().put("sessionId", s.id))
    }
  }

  suspend fun setOption(configId: String, value: String) = withContext(Dispatchers.IO) {
    setOptionInternal(configId, value)
  }

  private suspend fun setOptionInternal(configId: String, value: String) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val s = session ?: throw AcpException(-32000, "No session")
    val result = c.request("session/set_config_option", JSONObject().apply {
      put("sessionId", s.id)
      put("configId", configId)
      put("value", value)
    })
    val options = parseOptions(result.optJSONArray("configOptions"))
    if (options.isNotEmpty()) updateOptions(options)
  }

  private fun updateOptions(options: List<AcpOption>) {
    val s = session ?: return
    val modelOption = options.firstOrNull { it.category == "model" } ?: options.firstOrNull { it.id == "model" }
    val modeOption = options.firstOrNull { it.category == "mode" } ?: options.firstOrNull { it.id == "mode" }
    session = s.copy(
      options = options,
      models = modelOption?.choices ?: s.models,
      currentModel = modelOption?.current ?: s.currentModel,
      modes = modeOption?.choices ?: s.modes,
      currentMode = modeOption?.current ?: s.currentMode
    )
    onEvent?.invoke(AcpEvent.OptionsChanged(options))
  }

  fun close() {
    runCatching { client?.close() }
    client = null
    session = null
  }

  private fun handleNotification(method: String, params: JSONObject) {
    if (method != "session/update") return
    val update = params.optJSONObject("update") ?: return
    val emit = onEvent ?: return
    when (update.optString("sessionUpdate")) {
      "agent_message_chunk" -> emit(AcpEvent.AgentText(contentText(update.opt("content"))))
      "agent_thought_chunk" -> emit(AcpEvent.AgentThought(contentText(update.opt("content"))))
      "tool_call" -> emit(AcpEvent.ToolCall(
        id = update.optString("toolCallId"),
        title = update.optString("title"),
        name = update.optString("name").ifBlank { null },
        kind = update.optString("kind").ifBlank { null },
        status = update.optString("status").ifBlank { null },
        detail = toolDetail(update)
      ))
      "tool_call_update" -> emit(AcpEvent.ToolUpdate(
        id = update.optString("toolCallId"),
        status = update.optString("status").ifBlank { null },
        detail = toolDetail(update)
      ))
      "plan" -> {
        val entries = mutableListOf<String>()
        update.optJSONArray("entries")?.let { arr ->
          for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val status = e.optString("status")
            val content = e.optString("content")
            entries.add(if (status.isNotEmpty()) "[$status] $content" else content)
          }
        }
        emit(AcpEvent.Plan(entries))
      }
      "usage_update" -> {
        val cost = update.optJSONObject("cost")
        emit(AcpEvent.Usage(
          used = update.optLong("used"),
          size = update.optLong("size"),
          cost = cost?.let { "${it.optDouble("amount")} ${it.optString("currency")}" }
        ))
      }
      "notice" -> emit(AcpEvent.Notice(
        severity = update.optString("severity"),
        title = update.optString("title"),
        description = update.optString("description").ifBlank { null }
      ))
      "current_mode_update" -> emit(AcpEvent.ModeChanged(update.optString("currentModeId")))
      "config_option_update" -> {
        val options = parseOptions(update.optJSONArray("configOptions"))
        if (options.isNotEmpty()) updateOptions(options)
      }
      else -> Unit
    }
  }

  private fun parseSession(obj: JSONObject): AcpSession {
    val options = parseOptions(obj.optJSONArray("configOptions"))
    val modelsObj = obj.optJSONObject("models")
    val models = mutableListOf<AcpChoice>()
    modelsObj?.optJSONArray("availableModels")?.let { arr ->
      for (i in 0 until arr.length()) {
        val m = arr.optJSONObject(i) ?: continue
        models.add(AcpChoice(m.optString("modelId"), m.optString("name")))
      }
    }
    val modesObj = obj.optJSONObject("modes")
    val modes = mutableListOf<AcpChoice>()
    modesObj?.optJSONArray("availableModes")?.let { arr ->
      for (i in 0 until arr.length()) {
        val m = arr.optJSONObject(i) ?: continue
        modes.add(AcpChoice(m.optString("id"), m.optString("name")))
      }
    }
    val modelOption = options.firstOrNull { it.category == "model" } ?: options.firstOrNull { it.id == "model" }
    val modeOption = options.firstOrNull { it.category == "mode" } ?: options.firstOrNull { it.id == "mode" }
    return AcpSession(
      id = obj.optString("sessionId"),
      options = options,
      models = if (modelOption != null) modelOption.choices else models,
      currentModel = modelOption?.current ?: modelsObj?.optString("currentModelId"),
      modes = if (modeOption != null) modeOption.choices else modes,
      currentMode = modeOption?.current ?: modesObj?.optString("currentModeId")
    )
  }

  private fun parseOptions(arr: JSONArray?): List<AcpOption> {
    if (arr == null) return emptyList()
    val out = mutableListOf<AcpOption>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val choices = mutableListOf<AcpChoice>()
      val raw = o.optJSONArray("options") ?: JSONArray()
      for (j in 0 until raw.length()) {
        val item = raw.optJSONObject(j) ?: continue
        val grouped = item.optJSONArray("options")
        if (grouped != null) {
          for (k in 0 until grouped.length()) {
            val g = grouped.optJSONObject(k) ?: continue
            choices.add(AcpChoice(g.optString("value"), g.optString("name")))
          }
        } else {
          choices.add(AcpChoice(item.optString("value"), item.optString("name")))
        }
      }
      out.add(AcpOption(
        id = o.optString("id"),
        name = o.optString("name"),
        category = o.optString("category").ifBlank { null },
        current = o.optString("currentValue"),
        choices = choices
      ))
    }
    return out
  }

  private fun contentText(value: Any?): String = when (value) {
    is JSONObject -> when (value.optString("type")) {
      "text" -> value.optString("text")
      "resource" -> value.optJSONObject("resource")?.optString("text") ?: ""
      "resource_link" -> value.optString("name")
      else -> ""
    }
    is JSONArray -> (0 until value.length()).joinToString("") { contentText(value.opt(it)) }
    else -> ""
  }

  private fun toolDetail(obj: JSONObject): String? {
    val parts = mutableListOf<String>()
    obj.optJSONObject("rawInput")?.let { parts.add("input: ${it.toString().take(400)}") }
    obj.opt("rawInput")?.let { if (it !is JSONObject) parts.add("input: ${it.toString().take(400)}") }
    obj.optJSONArray("content")?.let { arr ->
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        when (item.optString("type")) {
          "content" -> contentText(item.opt("content")).takeIf { it.isNotBlank() }?.let { parts.add(it.take(800)) }
          "diff" -> {
            val path = item.optString("path")
            val added = item.optString("newText").lineSequence().count()
            parts.add("diff: $path ($added lines)")
          }
          "terminal" -> parts.add("terminal: ${item.optString("terminalId")}")
        }
      }
    }
    obj.opt("rawOutput")?.let { parts.add("output: ${it.toString().take(800)}") }
    return parts.joinToString("\n").ifBlank { null }
  }
}
