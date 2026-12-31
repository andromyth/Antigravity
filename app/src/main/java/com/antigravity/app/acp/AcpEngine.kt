package com.antigravity.app.acp

import android.content.Context
import com.antigravity.app.sandbox.Debian
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class AcpChoice(val value: String, val name: String)

data class AcpCommand(
  val name: String,
  val description: String,
  val inputHint: String? = null
)

data class AcpOption(
  val id: String,
  val name: String,
  val category: String?,
  var current: String,
  val choices: List<AcpChoice>,
  val description: String? = null
)

/**
 * One file riding a prompt. Exactly one payload is normally set:
 * - [dataBase64] + image mime -> ACP `image` block
 * - [text]                    -> ACP `resource` block with inline text
 * - [workspacePath]           -> ACP `resource_link` the agent can open
 * - [dataBase64] otherwise    -> ACP `resource` block with a binary blob
 */
data class PromptFile(
  val name: String,
  val mimeType: String,
  val text: String? = null,
  val dataBase64: String? = null,
  val workspacePath: String? = null,
  val size: Long = 0
)

data class AcpSession(
  val id: String,
  val options: List<AcpOption>,
  val models: List<AcpChoice>,
  val currentModel: String?,
  val modes: List<AcpChoice>,
  val currentMode: String?,
  val effortOption: AcpOption? = null,
  val commands: List<AcpCommand> = emptyList(),
  val title: String? = null
)

data class AcpConfig(
  val host: String,
  val port: Int,
  val apiKey: String?,
  val openRouterApiKey: String? = null,
  val cwd: String,
  val model: String?,
  val mode: String?,
  val effort: String? = null,
  val extraOptions: Map<String, String> = emptyMap(),
  val localDebian: Boolean = false,
  val engine: String = "agy",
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
    val input: String?,
    val output: String?
  ) : AcpEvent()
  data class ToolUpdate(
    val id: String,
    val status: String?,
    val input: String?,
    val output: String?
  ) : AcpEvent()
  data class Plan(val entries: List<String>) : AcpEvent()
  data class Usage(val used: Long, val size: Long, val cost: String?) : AcpEvent()
  data class Notice(val severity: String, val title: String, val description: String?) : AcpEvent()
  data class ModelChanged(val modelId: String) : AcpEvent()
  data class ModeChanged(val modeId: String) : AcpEvent()
  data class EffortChanged(val effortId: String) : AcpEvent()
  data class OptionsChanged(val options: List<AcpOption>) : AcpEvent()
  data class CommandsChanged(val commands: List<AcpCommand>) : AcpEvent()
  data class SessionInfoChanged(val title: String?) : AcpEvent()
  data class PromptDone(val stopReason: String) : AcpEvent()
  data class Error(val message: String) : AcpEvent()
}

class AcpEngine {
  private val sessionSwitchMutex = Mutex()
  private var client: AcpClient? = null
  private var appContext: Context? = null
  private var activeEngine: String = "agy"
  private var activeLocal: Boolean = false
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

    appContext = context.applicationContext
    activeEngine = config.engine
    activeLocal = config.localDebian

    val transport: AcpTransport = if (config.localDebian) {
      ProcessTransport(context, config.apiKey, config.openRouterApiKey, config.engine, config.cwd)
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

    var authWarning: String? = null
    var authAttempted = false
    if (config.engine != "opencode" && !config.apiKey.isNullOrBlank()) {
      if (authMethods.isNotEmpty() && !authMethods.contains("gemini-api-key")) {
        authWarning =
          "agy did not offer Gemini API key authentication (available: ${authMethods.joinToString(", ")})."
      } else {
        authAttempted = true
        try {
          c.request("authenticate", JSONObject().apply {
            put("methodId", "gemini-api-key")
            put("_meta", JSONObject().put("apiKey", config.apiKey))
          })
        } catch (e: Exception) {
          authWarning = "Gemini API key authentication failed: ${e.message ?: e.javaClass.simpleName}"
        }
      }
    }

    val parsed = try {
      openOrResumeSession(c, config.cwd, config.resumeSessionId, config.suppressReplayOnLoad)
    } catch (e: Exception) {
      val detail = e.message ?: e.javaClass.simpleName
      if (authWarning != null) {
        throw AcpException(-32000, "$authWarning Session failed: $detail")
      }
      val lower = detail.lowercase()
      if (lower.contains("authentication required") || lower.contains("not authenticated") || lower.contains("unauthorized")) {
        if (config.engine == "opencode") {
          throw AcpException(
            -32000,
            "OpenCode authentication failed. Pick a built-in OpenCode model or add an OpenRouter API key in Connection settings. ($detail)"
          )
        }
        throw AcpException(
          -32000,
          "agy is not signed in. Enter a Gemini API key, sign in with Google inside the Debian sandbox, " +
            "or use the Termux relay. ($detail)"
        )
      }
      throw e
    }
    if (authWarning != null && authAttempted) {
      onEvent(AcpEvent.Notice("warn", "API key not used", authWarning))
    }
    session = parsed

    applyInitialPreferences(config.model, config.mode, config.effort, config.extraOptions)

    val ready = session ?: parsed
    onEvent(AcpEvent.Ready(ready, authMethods))
    ready
  }

  suspend fun switchSession(
    cwd: String,
    resumeSessionId: String? = null,
    preferredModel: String? = null,
    preferredMode: String? = null,
    preferredEffort: String? = null,
    preferredOptions: Map<String, String> = emptyMap(),
    suppressReplayOnLoad: Boolean = false
  ): AcpSession {
    sessionSwitchMutex.lock()
    try {
      return withContext(Dispatchers.IO) {
        val c = client ?: throw AcpException(-32000, "Not connected")
        val prevModel = preferredModel ?: session?.currentModel
        val prevMode = preferredMode ?: session?.currentMode
        val prevEffort = preferredEffort ?: session?.effortOption?.current?.ifBlank { null }
        // Stop attributing late notifications from the old agent session while
        // the replacement session is being loaded or created.
        session = null
        val parsed = openOrResumeSession(c, cwd, resumeSessionId, suppressReplayOnLoad)
        session = parsed
        applyInitialPreferences(prevModel, prevMode, prevEffort, preferredOptions)
        val ready = session ?: parsed
        onEvent?.invoke(AcpEvent.Ready(ready, emptyList()))
        ready
      }
    } finally {
      sessionSwitchMutex.unlock()
    }
  }

  private suspend fun applyInitialPreferences(
    targetModel: String?,
    targetMode: String?,
    targetEffort: String?,
    extraOptions: Map<String, String>
  ) {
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
    if (!targetEffort.isNullOrBlank()) {
      val latestEffort = session?.effortOption
      if (latestEffort != null && (latestEffort.choices.isEmpty() || latestEffort.choices.any { it.value == targetEffort })) {
        runCatching { setEffortInternal(targetEffort) }
      }
    }
    if (extraOptions.isNotEmpty()) {
      val latestOptions = session?.options.orEmpty()
      val handledIds = setOfNotNull(
        latestOptions.firstOrNull { it.category == "model" || it.id == "model" }?.id,
        latestOptions.firstOrNull { it.category == "mode" || it.id == "mode" }?.id,
        findEffortOption(latestOptions)?.id
      )
      for ((optId, value) in extraOptions) {
        if (optId in handledIds) continue
        val opt = latestOptions.firstOrNull { it.id == optId } ?: continue
        if (opt.choices.isEmpty() || opt.choices.any { it.value == value }) {
          runCatching { setOptionInternal(opt.id, value) }
        }
      }
    }
  }

  private fun effectiveCwd(cwd: String): String {
    val ctx = appContext
    return if (ctx != null && activeLocal && activeEngine == "opencode") {
      Debian.hostWorkspacePath(ctx, cwd)
    } else {
      cwd
    }
  }

  private suspend fun openOrResumeSession(
    c: AcpClient,
    cwd: String,
    resumeSessionId: String?,
    suppressReplay: Boolean
  ): AcpSession {
    val sessionCwd = effectiveCwd(cwd)
    if (!resumeSessionId.isNullOrBlank()) {
      suppressingReplay = suppressReplay
      val loaded = try {
        runCatching {
          c.request("session/load", JSONObject().apply {
            put("sessionId", resumeSessionId)
            put("cwd", sessionCwd)
            put("mcpServers", JSONArray())
          }, 15_000)
        }.getOrNull()
      } finally {
        suppressingReplay = false
      }
      if (loaded != null && loaded.optString("sessionId") == resumeSessionId) {
        return parseSession(loaded)
      }
    }
    val created = c.request("session/new", JSONObject().apply {
      put("cwd", sessionCwd)
      put("mcpServers", JSONArray())
    }, 60_000)
    return parseSession(created)
  }

  suspend fun prompt(text: String, files: List<PromptFile> = emptyList()) {
    val c = client ?: throw AcpException(-32000, "Not connected")
    val s = session ?: throw AcpException(-32000, "No session")
    try {
      val prompt = JSONArray()
      val composed = composePromptText(text, files)
      if (composed.isNotBlank()) {
        prompt.put(JSONObject().apply {
          put("type", "text")
          put("text", composed)
        })
      }
      for (file in files) {
        fileBlock(file)?.let { prompt.put(it) }
      }
      val result = c.request("session/prompt", JSONObject().apply {
        put("sessionId", s.id)
        put("prompt", prompt)
      }, 0)
      onEvent?.invoke(AcpEvent.PromptDone(result.optString("stopReason", "end_turn")))
    } catch (e: AcpException) {
      onEvent?.invoke(AcpEvent.Error(e.message ?: "Prompt failed"))
    }
  }

  private fun composePromptText(text: String, files: List<PromptFile>): String {
    if (files.isEmpty()) return text
    val sb = StringBuilder()
    if (text.isNotBlank()) sb.append(text.trim()).append("\n\n")
    sb.append("[Attached files]\n")
    for (file in files) {
      sb.append("- ").append(file.name)
        .append(" (").append(file.mimeType).append(", ").append(file.size).append(" bytes")
      file.workspacePath?.let { sb.append(", workspace path: ").append(it) }
      sb.append(")\n")
    }
    if (text.isBlank()) sb.insert(0, "Please inspect the attached file(s).\n\n")
    return sb.toString().trim()
  }

  private fun fileBlock(file: PromptFile): JSONObject? {
    val uri = file.workspacePath?.let { fileUri(it) }
      ?: ("file://" + file.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    return when {
      file.mimeType.startsWith("image/") && file.dataBase64 != null ->
        JSONObject().apply {
          put("type", "image")
          put("data", file.dataBase64)
          put("mimeType", file.mimeType)
        }
      file.text != null ->
        JSONObject().apply {
          put("type", "resource")
          put("resource", JSONObject().apply {
            put("uri", uri)
            put("mimeType", file.mimeType)
            put("text", file.text)
          })
        }
      file.workspacePath != null ->
        JSONObject().apply {
          put("type", "resource_link")
          put("uri", fileUri(file.workspacePath))
          put("name", file.name)
          put("mimeType", file.mimeType)
          put("size", file.size)
        }
      file.dataBase64 != null ->
        JSONObject().apply {
          put("type", "resource")
          put("resource", JSONObject().apply {
            put("uri", uri)
            put("mimeType", file.mimeType)
            put("blob", file.dataBase64)
          })
        }
      else -> null
    }
  }

  private fun fileUri(path: String): String =
    if (path.startsWith("file://")) path else "file://$path"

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

  suspend fun setEffort(effortId: String) = withContext(Dispatchers.IO) {
    setEffortInternal(effortId)
  }

  suspend fun setOption(configId: String, value: String) = withContext(Dispatchers.IO) {
    val appliedViaConfigOptions = setOptionInternal(configId, value)
    if (!appliedViaConfigOptions) {
      val s = session
      val effortOpt = s?.let { findEffortOption(it.options) }
      if (effortOpt != null && effortOpt.id == configId) {
        val updated = effortOpt.copy(current = value)
        session = s.copy(
          options = s.options.map { if (it.id == configId) updated else it },
          effortOption = updated
        )
        onEvent?.invoke(AcpEvent.EffortChanged(value))
      }
    }
    Unit
  }

  private suspend fun setEffortInternal(effortId: String) {
    val s = session ?: throw AcpException(-32000, "No session")
    val opt = findEffortOption(s.options)
      ?: throw AcpException(-32602, "Thinking effort is not adjustable for the active model")
    val appliedViaConfigOptions = setOptionInternal(opt.id, effortId)
    if (!appliedViaConfigOptions) {
      val updated = opt.copy(current = effortId)
      session = session?.let { cur ->
        cur.copy(
          options = cur.options.map { if (it.id == opt.id) updated else it },
          effortOption = updated
        )
      }
      onEvent?.invoke(AcpEvent.EffortChanged(effortId))
    }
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

  private fun findEffortOption(options: List<AcpOption>): AcpOption? =
    options.firstOrNull { it.category?.lowercase(Locale.ROOT) in EFFORT_KEYS }
      ?: options.firstOrNull { it.id.lowercase(Locale.ROOT) in EFFORT_KEYS }
      ?: options.firstOrNull {
        it.name.contains("thinking", ignoreCase = true) || it.name.contains("effort", ignoreCase = true)
      }

  private fun updateOptions(options: List<AcpOption>) {
    val s = session ?: return
    val modelOption = options.firstOrNull { it.category == "model" } ?: options.firstOrNull { it.id == "model" }
    val modeOption = options.firstOrNull { it.category == "mode" } ?: options.firstOrNull { it.id == "mode" }
    val effortOption = findEffortOption(options)
    session = s.copy(
      options = options,
      models = modelOption?.choices ?: s.models,
      currentModel = modelOption?.current?.ifBlank { null } ?: s.currentModel,
      modes = modeOption?.choices ?: s.modes,
      currentMode = modeOption?.current?.ifBlank { null } ?: s.currentMode,
      effortOption = effortOption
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
    val activeSessionId = session?.id ?: return
    val notificationSessionId = params.optString("sessionId")
    // ACP notifications are session-scoped. Drop missing, stale, or foreign
    // IDs rather than allowing another conversation's chunks into this chat.
    if (notificationSessionId.isBlank() || notificationSessionId != activeSessionId) return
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
        input = toolInput(update),
        output = toolOutput(update)
      ))
      "tool_call_update" -> emit(AcpEvent.ToolUpdate(
        id = update.optString("toolCallId"),
        status = update.optString("status").ifBlank { null },
        input = toolInput(update),
        output = toolOutput(update)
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
      "available_commands_update" -> {
        val cmds = parseCommands(update.optJSONArray("availableCommands"))
        session = session?.copy(commands = cmds)
        emit(AcpEvent.CommandsChanged(cmds))
      }
      "session_info_update" -> {
        val title = update.optString("title").ifBlank { null }
        if (title != null) {
          session = session?.copy(title = title)
          emit(AcpEvent.SessionInfoChanged(title))
        }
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
    val effortOption = findEffortOption(options)
    val commands = parseCommands(obj.optJSONArray("availableCommands"))
    val title = obj.optString("title").ifBlank { null }
    return AcpSession(
      id = obj.optString("sessionId"),
      options = options,
      models = if (modelOption != null && modelOption.choices.isNotEmpty()) modelOption.choices else models,
      currentModel = modelOption?.current?.ifBlank { null } ?: modelsObj?.optString("currentModelId")?.ifBlank { null },
      modes = if (modeOption != null && modeOption.choices.isNotEmpty()) modeOption.choices else modes,
      currentMode = modeOption?.current?.ifBlank { null } ?: modesObj?.optString("currentModeId")?.ifBlank { null },
      effortOption = effortOption,
      commands = commands,
      title = title
    )
  }

  private fun parseCommands(arr: JSONArray?): List<AcpCommand> {
    if (arr == null) return emptyList()
    val out = mutableListOf<AcpCommand>()
    for (i in 0 until arr.length()) {
      val c = arr.optJSONObject(i) ?: continue
      val name = c.optString("name").trim()
      if (name.isEmpty()) continue
      val hint = c.optJSONObject("input")?.optString("hint")?.ifBlank { null }
      out.add(AcpCommand(
        name = name,
        description = c.optString("description"),
        inputHint = hint
      ))
    }
    return out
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
      if (choices.isEmpty() && o.optString("type") == "boolean") {
        choices.add(AcpChoice("true", "Enabled"))
        choices.add(AcpChoice("false", "Disabled"))
      }
      out.add(AcpOption(
        id = o.optString("id"),
        name = o.optString("name"),
        category = o.optString("category").ifBlank { null },
        current = o.optString("currentValue"),
        choices = choices,
        description = o.optString("description").ifBlank { null }
      ))
    }
    return out
  }

  companion object {
    private val EFFORT_KEYS = setOf("thought_level", "thinking_level", "effort", "reasoning_effort")
    private val OUTPUT_TEXT_KEYS = listOf("output", "stdout", "text", "content", "result")
    private const val TOOL_INPUT_VALUE_LIMIT = 8000
    private const val TOOL_INPUT_LIMIT = 12000
    private const val TOOL_OUTPUT_LIMIT = 12000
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

  private fun toolInput(obj: JSONObject): String? {
    val raw = obj.opt("rawInput") ?: return null
    if (raw == JSONObject.NULL) return null
    val formatted = when (raw) {
      is JSONObject -> {
        if (raw.length() == 0) return null
        val out = StringBuilder()
        val keys = raw.keys()
        while (keys.hasNext()) {
          val key = keys.next()
          val value = raw.opt(key)
          val text = if (value == null || value == JSONObject.NULL) "null" else value.toString()
          if (out.isNotEmpty()) out.append('\n')
          out.append(key).append(": ").append(text.take(TOOL_INPUT_VALUE_LIMIT))
        }
        out.toString()
      }
      is JSONArray -> raw.toString(2)
      else -> raw.toString()
    }
    return formatted.trimEnd().takeIf { it.isNotBlank() }?.take(TOOL_INPUT_LIMIT)
  }

  private fun toolOutput(obj: JSONObject): String? {
    val extras = mutableListOf<String>()
    var contentBody: String? = null
    obj.optJSONArray("content")?.let { arr ->
      val texts = mutableListOf<String>()
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        when (item.optString("type")) {
          "content" -> contentText(item.opt("content")).trimEnd()
            .takeIf { it.isNotBlank() }
            ?.let { texts.add(it) }
          "diff" -> {
            val path = item.optString("path")
            val added = item.optString("newText").lineSequence().count()
            extras.add("diff: $path ($added lines)")
          }
          "terminal" -> extras.add("terminal: ${item.optString("terminalId")}")
        }
      }
      if (texts.isNotEmpty()) contentBody = texts.joinToString("\n")
    }

    val parts = mutableListOf<String>()
    val rawText = rawOutputText(obj.opt("rawOutput"))
    val body = contentBody
    if (rawText != null) {
      parts.add(rawText)
      if (body != null && !rawText.contains(body.trim()) && !body.contains(rawText)) {
        parts.add(body)
      }
    } else if (body != null) {
      parts.add(body)
    }
    parts.addAll(extras)
    return parts.joinToString("\n").trimEnd().takeIf { it.isNotBlank() }?.take(TOOL_OUTPUT_LIMIT)
  }

  private fun rawOutputText(raw: Any?): String? {
    if (raw == null || raw == JSONObject.NULL) return null
    val text = when (raw) {
      is JSONObject -> {
        var found: String? = null
        for (key in OUTPUT_TEXT_KEYS) {
          val value = raw.opt(key)
          if (value != null && value != JSONObject.NULL) {
            val candidate = value.toString()
            if (candidate.isNotBlank()) {
              found = candidate
              break
            }
          }
        }
        found ?: raw.toString()
      }
      is JSONArray -> raw.toString()
      else -> raw.toString()
    }
    return text.trimEnd().takeIf { it.isNotBlank() }
  }
}
