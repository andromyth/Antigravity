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
  val resumeSessionId: String? = null,
  val suppressReplayOnLoad: Boolean = false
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
  data class ModelChanged(val modelId: String) : AcpEvent()
  data class ModeChanged(val modeId: String) : AcpEvent()
  data class OptionsChanged(val options: List<AcpOption>) : AcpEvent()
  data class PromptDone(val stopReason: String) : AcpEvent()
  data class Error(val message: String) : AcpEvent()
}

class AcpEngine {
  private var client: AcpClient? = null
  private var onEvent: ((AcpEvent) -> Unit)? = null
  private var onPermission: (suspend (JSONObject) -> JSONObject)? = null
  @Volatile private var suppressingReplay = false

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
      ProcessTransport(context, config.apiKey)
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
      }.onFailure { err ->
        onEvent(AcpEvent.Notice("warn", "API key auth warning", err.message))
      }
    }

    val parsed = openOrResumeSession(c, config.cwd, config.resumeSessionId, config.suppressReplayOnLoad)
    session = parsed

    applyInitialPreferences(config.model, config.mode)

    val ready = session ?: parsed
    onEvent(AcpEvent.Ready(ready, authMethods))
    ready
  }

  suspend fun switchSession(
    cwd: String,
    resumeSessionId: String? = null,
    preferredModel: String? = null,
    preferredMode: String? = null,
    suppressReplayOnLoad: Boolean = false
  ): AcpSession = withContext(Dispatchers.IO) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val prevModel = preferredModel ?: session?.currentModel
    val prevMode = preferredMode ?: session?.currentMode
    val parsed = openOrResumeSession(c, cwd, resumeSessionId, suppressReplayOnLoad)
    session = parsed
    applyInitialPreferences(prevModel, prevMode)
    val ready = session ?: parsed
    onEvent?.invoke(AcpEvent.Ready(ready, emptyList()))
    ready
  }

  private suspend fun applyInitialPreferences(targetModel: String?, targetMode: String?) {
    val parsed = session ?: return
    if (!targetModel.isNullOrBlank()) {
      val knownModels = parsed.models
      if (knownModels.isEmpty() || knownModels.any { it.value == targetModel }) {
        runCatching { setModelInternal(targetModel) }.onFailure { err ->
          onEvent?.invoke(AcpEvent.Notice("warn", "Model switch failed", "Requested $targetModel: ${err.message}"))
        }
      } else {
        onEvent?.invoke(
          AcpEvent.Notice(
            "warn",
            "Saved model unavailable",
            "$targetModel is unavailable; using ${parsed.currentModel ?: "default"}"
          )
        )
      }
    }
    if (!targetMode.isNullOrBlank()) {
      val knownModes = parsed.modes
      if (knownModes.isEmpty() || knownModes.any { it.value == targetMode }) {
        runCatching { setModeInternal(targetMode) }
      }
    }
  }

  private suspend fun openOrResumeSession(
    c: AcpClient,
    cwd: String,
    resumeSessionId: String?,
    suppressReplay: Boolean
  ): AcpSession {
    if (!resumeSessionId.isNullOrBlank()) {
      suppressingReplay = suppressReplay
      val loaded = try {
        runCatching {
          c.request("session/load", JSONObject().apply {
            put("sessionId", resumeSessionId)
            put("cwd", cwd)
            put("mcpServers", JSONArray())
          }, 15_000)
        }.getOrNull()
      } finally {
        suppressingReplay = false
      }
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

  suspend fun setModel(modelId: String) = withContext(Dispatchers.IO) {
    setModelInternal(modelId)
  }

  suspend fun setMode(modeId: String) = withContext(Dispatchers.IO) {
    setModeInternal(modeId)
  }

  suspend fun setOption(configId: String, value: String) = withContext(Dispatchers.IO) {
    setOptionInternal(configId, value)
    Unit
  }

  private suspend fun setModelInternal(modelId: String) {
    setPreferenceInternal(
      category = "model",
      fallbackConfigId = "model",
      legacyMethod = "session/set_model",
      legacyParamKey = "modelId",
      value = modelId
    ) { applied ->
      session = session?.copy(currentModel = applied)
      onEvent?.invoke(AcpEvent.ModelChanged(applied))
    }
  }

  private suspend fun setModeInternal(modeId: String) {
    setPreferenceInternal(
      category = "mode",
      fallbackConfigId = "mode",
      legacyMethod = "session/set_mode",
      legacyParamKey = "modeId",
      value = modeId
    ) { applied ->
      session = session?.copy(currentMode = applied)
      onEvent?.invoke(AcpEvent.ModeChanged(applied))
    }
  }

  private suspend fun setPreferenceInternal(
    category: String,
    fallbackConfigId: String,
    legacyMethod: String,
    legacyParamKey: String,
    value: String,
    onLocalApply: (String) -> Unit
  ) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val s = session ?: throw AcpException(-32000, "No session")
    val opt = s.options.firstOrNull { it.category == category } ?: s.options.firstOrNull { it.id == fallbackConfigId }

    var appliedViaConfigOptions = false
    if (opt != null) {
      try {
        appliedViaConfigOptions = setOptionInternal(opt.id, value)
      } catch (primaryErr: AcpException) {
        try {
          c.request(legacyMethod, JSONObject().apply {
            put("sessionId", s.id)
            put(legacyParamKey, value)
          })
        } catch (_: Exception) {
          throw primaryErr
        }
      }
    } else {
      try {
        c.request(legacyMethod, JSONObject().apply {
          put("sessionId", s.id)
          put(legacyParamKey, value)
        })
      } catch (legacyErr: AcpException) {
        if (legacyErr.code == -32601) {
          appliedViaConfigOptions = setOptionInternal(fallbackConfigId, value)
        } else {
          throw legacyErr
        }
      }
    }

    if (!appliedViaConfigOptions) {
      opt?.current = value
      onLocalApply(value)
    }
  }

  private suspend fun setOptionInternal(configId: String, value: String): Boolean {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val s = session ?: throw AcpException(-32000, "No session")
    val result = c.request("session/set_config_option", JSONObject().apply {
      put("sessionId", s.id)
      put("configId", configId)
      put("value", value)
    })
    val options = parseOptions(result.optJSONArray("configOptions"))
    if (options.isNotEmpty()) {
      updateOptions(options)
      return true
    }
    return false
  }

  private fun updateOptions(options: List<AcpOption>) {
    val s = session ?: return
    val modelOption = options.firstOrNull { it.category == "model" } ?: options.firstOrNull { it.id == "model" }
    val modeOption = options.firstOrNull { it.category == "mode" } ?: options.firstOrNull { it.id == "mode" }
    session = s.copy(
      options = options,
      models = modelOption?.choices ?: s.models,
      currentModel = modelOption?.current?.ifBlank { null } ?: s.currentModel,
      modes = modeOption?.choices ?: s.modes,
      currentMode = modeOption?.current?.ifBlank { null } ?: s.currentMode
    )
    onEvent?.invoke(AcpEvent.OptionsChanged(options))
  }

  fun close() {
    suppressingReplay = false
    runCatching { client?.close() }
    client = null
    session = null
  }

  private fun handleNotification(method: String, params: JSONObject) {
    if (method != "session/update") return
    val update = params.optJSONObject("update") ?: return
    val emit = onEvent ?: return
    val kind = update.optString("sessionUpdate")
    if (suppressingReplay && kind in setOf(
        "agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update", "plan", "notice"
      )
    ) {
      return
    }
    when (kind) {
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
      "current_model_update" -> {
        val modelId = update.optString("currentModelId").ifBlank { update.optString("modelId") }
        if (modelId.isNotBlank()) {
          session = session?.copy(currentModel = modelId)
          emit(AcpEvent.ModelChanged(modelId))
        }
      }
      "current_mode_update" -> {
        val modeId = update.optString("currentModeId")
        if (modeId.isNotBlank()) {
          session = session?.copy(currentMode = modeId)
          emit(AcpEvent.ModeChanged(modeId))
        }
      }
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
      models = if (modelOption != null && modelOption.choices.isNotEmpty()) modelOption.choices else models,
      currentModel = modelOption?.current?.ifBlank { null } ?: modelsObj?.optString("currentModelId")?.ifBlank { null },
      modes = if (modeOption != null && modeOption.choices.isNotEmpty()) modeOption.choices else modes,
      currentMode = modeOption?.current?.ifBlank { null } ?: modesObj?.optString("currentModeId")?.ifBlank { null }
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
