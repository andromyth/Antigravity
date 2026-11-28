package com.antigravity.app.acp

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.R
import com.antigravity.app.sandbox.Debian
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AcpActivity : AppCompatActivity() {
  private val engine = AcpEngine()
  private val chatLog = StringBuilder()
  private val thinkingLog = StringBuilder()
  private val activityLog = StringBuilder()

  private lateinit var status: TextView
  private lateinit var host: EditText
  private lateinit var port: EditText
  private lateinit var apiKey: EditText
  private lateinit var cwd: EditText
  private lateinit var local: CheckBox
  private lateinit var modelSpinner: Spinner
  private lateinit var modeSpinner: Spinner
  private lateinit var btnConnect: Button
  private lateinit var btnConnectionSettings: Button
  private lateinit var connectionPanel: LinearLayout
  private lateinit var btnNew: Button
  private lateinit var btnSetup: Button
  private lateinit var btnClear: Button
  private lateinit var messages: TextView
  private lateinit var thoughts: TextView
  private lateinit var activityMessages: TextView
  private lateinit var chatScroll: ScrollView
  private lateinit var thinkingScroll: ScrollView
  private lateinit var activityScroll: ScrollView
  private lateinit var tabChat: Button
  private lateinit var tabThinking: Button
  private lateinit var tabActivity: Button
  private var activeTab = "chat"
  private lateinit var input: EditText
  private lateinit var btnSend: Button
  private lateinit var btnStop: Button

  private var connected = false
  private var working = false
  private var suppressSpinner = false
  private var streamMode = ""
  private var modelChoices: List<AcpChoice> = emptyList()
  private var modeChoices: List<AcpChoice> = emptyList()
  private var usedTokens: Long? = null
  private var contextSize: Long? = null
  private var permissionDialog: AlertDialog? = null
  private var permissionResolver: ((JSONObject) -> Unit)? = null

  private val prefs by lazy { getSharedPreferences("acp_settings", Context.MODE_PRIVATE) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_acp)

    status = findViewById(R.id.status)
    host = findViewById(R.id.host)
    port = findViewById(R.id.port)
    apiKey = findViewById(R.id.apikey)
    cwd = findViewById(R.id.cwd)
    local = findViewById(R.id.local_debian)
    modelSpinner = findViewById(R.id.model)
    modeSpinner = findViewById(R.id.mode)
    btnConnect = findViewById(R.id.btn_connect)
    btnConnectionSettings = findViewById(R.id.btn_connection_settings)
    connectionPanel = findViewById(R.id.connection_panel)
    btnConnectionSettings.setOnClickListener {
      connectionPanel.visibility = if (connectionPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
      refreshUi()
    }
    btnNew = findViewById(R.id.btn_new)
    btnSetup = findViewById(R.id.btn_setup)
    btnClear = findViewById(R.id.btn_clear)
    messages = findViewById(R.id.messages)
    thoughts = findViewById(R.id.thoughts)
    activityMessages = findViewById(R.id.activity_messages)
    chatScroll = findViewById(R.id.chat_scroll)
    thinkingScroll = findViewById(R.id.thinking_scroll)
    activityScroll = findViewById(R.id.activity_scroll)
    tabChat = findViewById(R.id.tab_chat)
    tabThinking = findViewById(R.id.tab_thinking)
    tabActivity = findViewById(R.id.tab_activity)
    tabChat.setOnClickListener { showTab("chat") }
    tabThinking.setOnClickListener { showTab("thinking") }
    tabActivity.setOnClickListener { showTab("activity") }
    showTab("chat")
    input = findViewById(R.id.input)
    btnSend = findViewById(R.id.btn_send)
    btnStop = findViewById(R.id.btn_stop)

    host.setText(prefs.getString("host", "127.0.0.1"))
    port.setText(prefs.getString("port", "8765"))
    apiKey.setText(prefs.getString("api_key", ""))
    cwd.setText(intent.getStringExtra("cwd") ?: prefs.getString("cwd", "/data/data/com.termux/files/home"))
    val savedCwd = cwd.text.toString().trim()
    val usesDebianWorkspace = savedCwd == "/root/project" || savedCwd.startsWith("/root/project/")
    local.isChecked = intent.getBooleanExtra("local_debian", prefs.getBoolean("local_debian", false) || usesDebianWorkspace)
    if (intent.hasExtra("local_debian")) prefs.edit().putBoolean("local_debian", local.isChecked).apply()
    local.setOnCheckedChangeListener { _, checked ->
      prefs.edit().putBoolean("local_debian", checked).apply()
      refreshUi()
    }

    btnConnect.setOnClickListener { if (connected) disconnect() else connect() }
    btnNew.setOnClickListener {
      if (!connected) { connect(); return@setOnClickListener }
      disconnect()
      connect()
    }
    btnSetup.setOnClickListener { showSetup(null) }
    btnClear.setOnClickListener {
      chatLog.setLength(0)
      thinkingLog.setLength(0)
      activityLog.setLength(0)
      streamMode = ""
      flush()
    }
    btnSend.setOnClickListener {
      val text = input.text.toString().trim()
      if (text.isEmpty() || !connected || working) return@setOnClickListener
      input.text.clear()
      appendChatLine("You: $text")
      working = true
      refreshUi()
      lifecycleScope.launch(Dispatchers.IO) {
        try {
          engine.prompt(text)
        } catch (e: Exception) {
          runOnUiThread { appendLine("[error] ${e.message}"); working = false; refreshUi() }
        }
      }
    }
    btnStop.setOnClickListener {
      resolvePermission(cancelledOutcome())
      engine.cancel()
      working = false
      appendLine("[cancelled]")
      refreshUi()
    }

    modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
      override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
        if (suppressSpinner || !connected) return
        val choice = modelChoices.getOrNull(position) ?: return
        applyOption(modelConfigId(), choice.value)
      }
      override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }
    modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
      override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
        if (suppressSpinner || !connected) return
        val choice = modeChoices.getOrNull(position) ?: return
        applyOption(modeConfigId(), choice.value)
      }
      override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    refreshUi()
  }

  override fun onDestroy() {
    resolvePermission(cancelledOutcome())
    engine.close()
    super.onDestroy()
  }

  private fun connect() {
    val selectedCwd = cwd.text.toString().trim()
    if (selectedCwd == "/root/project" || selectedCwd.startsWith("/root/project/")) {
      local.isChecked = true
    }
    if (local.isChecked && (!Debian.probeOk(this) || !Debian.agyReady(this))) {
      status.text = "Preparing local Debian agent..."
      btnConnect.isEnabled = false
      appendLine("Preparing Debian 12, Git, and the official agent engine...")
      lifecycleScope.launch {
        val ok = withContext(Dispatchers.IO) {
          Debian.install(this@AcpActivity) { msg -> runOnUiThread { appendLine(msg) } } &&
            Debian.probeOk(this@AcpActivity) && Debian.agyReady(this@AcpActivity)
        }
        btnConnect.isEnabled = true
        if (ok) {
          doConnect()
        } else {
          status.text = "Local agent setup failed"
          appendLine("[error] Debian or the official agent engine is not ready")
          showSetup("local Debian agent setup failed")
        }
      }
      return
    }
    doConnect()
  }

  private fun doConnect() {
    val hostValue = host.text.toString().trim().ifBlank { "127.0.0.1" }
    val portValue = port.text.toString().trim().toIntOrNull() ?: 8765
    val rawCwd = cwd.text.toString().trim().ifBlank { "/data/data/com.termux/files/home" }
    val useLocalDebian = local.isChecked || rawCwd == "/root/project" || rawCwd.startsWith("/root/project/")
    if (useLocalDebian && !local.isChecked) {
      local.isChecked = true
      prefs.edit().putBoolean("local_debian", true).apply()
    }
    val cwdValue = if (useLocalDebian && rawCwd.startsWith("/data/data/com.termux")) "/root" else rawCwd
    if (useLocalDebian && (cwdValue == "/root/project" || cwdValue.startsWith("/root/project/"))) {
      val projectsRoot = java.io.File(filesDir, "projects").canonicalFile
      val relative = cwdValue.removePrefix("/root/project").trimStart('/')
      val workspace = java.io.File(projectsRoot, relative).canonicalFile
      if (workspace != projectsRoot && !workspace.path.startsWith(projectsRoot.path + java.io.File.separator)) {
        appendLine("[error] Workspace path must stay inside /root/project")
        status.text = "Invalid workspace path"
        refreshUi()
        return
      }
      if (!workspace.exists() && !workspace.mkdirs()) {
        appendLine("[error] Cannot create local workspace: $cwdValue")
        status.text = "Workspace unavailable"
        refreshUi()
        return
      }
      if (!workspace.isDirectory) {
        appendLine("[error] Workspace is not a directory: $cwdValue")
        status.text = "Workspace unavailable"
        refreshUi()
        return
      }
    }
    val keyValue = apiKey.text.toString().trim().ifBlank { null }

    prefs.edit()
      .putString("host", hostValue)
      .putString("port", portValue.toString())
      .putString("api_key", keyValue ?: "")
      .putString("cwd", rawCwd)
      .apply()

    status.text = if (local.isChecked) "Connecting to Debian agent engine..." else "Connecting to $hostValue:$portValue..."
    btnConnect.isEnabled = false
    appendLine(if (local.isChecked) "Connecting to local Debian agent ($cwdValue)" else "Connecting to $hostValue:$portValue ($cwdValue)")

    lifecycleScope.launch {
      try {
        val session = engine.connect(
          this@AcpActivity,
          AcpConfig(
            hostValue,
            portValue,
            keyValue,
            cwdValue,
            selectedValue(modelSpinner, modelChoices),
            selectedValue(modeSpinner, modeChoices)?.takeUnless { it == "auto" } ?: "accept-edits",
            useLocalDebian
          ),
          lifecycleScope,
          { event -> runOnUiThread { render(event) } },
          { params -> askPermission(params) }
        )
        connected = true
        connectionPanel.visibility = View.GONE
        populateSpinners(session)
        appendLine("Connected. Session ${session.id}")
        refreshUi()
      } catch (e: Exception) {
        connected = false
        status.text = "Connection failed"
        appendLine("[error] ${e.message}")
        showSetup(e.message)
        refreshUi()
      } finally {
        btnConnect.isEnabled = true
      }
    }
  }

  private fun disconnect() {
    resolvePermission(cancelledOutcome())
    engine.close()
    connected = false
    working = false
    streamMode = ""
    usedTokens = null
    contextSize = null
    appendLine("[disconnected]")
    refreshUi()
  }

  private fun applyOption(configId: String, value: String) {
    lifecycleScope.launch(Dispatchers.IO) {
      try {
        engine.setOption(configId, value)
      } catch (e: Exception) {
        runOnUiThread { Toast.makeText(this@AcpActivity, "Option failed: ${e.message}", Toast.LENGTH_SHORT).show() }
      }
    }
  }

  private fun modelConfigId(): String =
    engine.session?.options?.firstOrNull { it.category == "model" }?.id ?: "model"

  private fun modeConfigId(): String =
    engine.session?.options?.firstOrNull { it.category == "mode" }?.id ?: "mode"

  private fun selectedValue(spinner: Spinner, choices: List<AcpChoice>): String? =
    choices.getOrNull(spinner.selectedItemPosition)?.value

  private fun render(event: AcpEvent) {
    when (event) {
      is AcpEvent.Ready -> {
        populateSpinners(event.session)
        refreshUi()
      }
      is AcpEvent.AgentText -> appendStream("text", event.text)
      is AcpEvent.AgentThought -> appendStream("thought", event.text)
      is AcpEvent.ToolCall -> {
        val kind = event.kind ?: "tool"
        appendLine("[${kind}] ${event.title}")
        event.detail?.let { appendLine(it) }
      }
      is AcpEvent.ToolUpdate -> {
        val head = "[${event.status ?: "update"}]"
        appendLine(head)
        event.detail?.let { appendLine(it) }
      }
      is AcpEvent.Plan -> {
        appendLine("Plan:")
        event.entries.forEach { appendLine("  $it") }
      }
      is AcpEvent.Usage -> {
        usedTokens = event.used
        contextSize = event.size
        refreshStatus()
      }
      is AcpEvent.Notice -> {
        appendLine("[${event.severity}] ${event.title}" + (event.description?.let { ": $it" } ?: ""))
      }
      is AcpEvent.ModeChanged -> {
        val idx = modeChoices.indexOfFirst { it.value == event.modeId }
        if (idx >= 0) {
          suppressSpinner = true
          modeSpinner.setSelection(idx)
          suppressSpinner = false
        }
        refreshStatus()
      }
      is AcpEvent.OptionsChanged -> {
        engine.session?.let { populateSpinners(it) }
      }
      is AcpEvent.PromptDone -> {
        appendLine("---")
        working = false
        refreshUi()
      }
      is AcpEvent.Error -> {
        appendLine("[error] ${event.message}")
        working = false
        refreshUi()
      }
    }
  }

  private fun populateSpinners(session: AcpSession) {
    modelChoices = session.models
    modeChoices = session.modes.filterNot { it.value == "auto" }
    suppressSpinner = true
    setSpinner(modelSpinner, modelChoices, session.currentModel)
    setSpinner(modeSpinner, modeChoices, session.currentMode)
    suppressSpinner = false
    refreshStatus()
  }

  private fun setSpinner(spinner: Spinner, choices: List<AcpChoice>, current: String?) {
    val names = if (choices.isEmpty()) listOf("default") else choices.map { it.name }
    val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    spinner.adapter = adapter
    val idx = choices.indexOfFirst { it.value == current }
    if (idx >= 0) spinner.setSelection(idx)
  }

  private fun appendStream(kind: String, text: String) {
    if (text.isEmpty()) return
    val target = if (kind == "thought") thinkingLog else chatLog
    if (streamMode != kind) {
      if (streamMode.isNotEmpty()) target.append("\n")
      streamMode = kind
    }
    target.append(text)
    flush()
  }

  private fun appendChatLine(line: String) {
    if (streamMode.isNotEmpty()) chatLog.append("\n")
    streamMode = ""
    chatLog.append(line).append("\n")
    flush()
  }

  private fun appendLine(line: String) {
    if (streamMode.isNotEmpty()) activityLog.append("\n")
    streamMode = ""
    activityLog.append(line).append("\n")
    flush()
  }

  private fun showTab(tab: String) {
    activeTab = tab
    chatScroll.visibility = if (tab == "chat") View.VISIBLE else View.GONE
    thinkingScroll.visibility = if (tab == "thinking") View.VISIBLE else View.GONE
    activityScroll.visibility = if (tab == "activity") View.VISIBLE else View.GONE
    tabChat.isSelected = tab == "chat"
    tabThinking.isSelected = tab == "thinking"
    tabActivity.isSelected = tab == "activity"
    tabChat.alpha = if (tab == "chat") 1f else 0.6f
    tabThinking.alpha = if (tab == "thinking") 1f else 0.6f
    tabActivity.alpha = if (tab == "activity") 1f else 0.6f
    flush()
  }

  private fun flush() {
    messages.text = chatLog.toString()
    thoughts.text = thinkingLog.toString()
    activityMessages.text = activityLog.toString()
    when (activeTab) {
      "thinking" -> thinkingScroll.smoothScrollTo(0, thoughts.bottom)
      "activity" -> activityScroll.smoothScrollTo(0, activityMessages.bottom)
      else -> chatScroll.smoothScrollTo(0, messages.bottom)
    }
  }

  private fun refreshUi() {
    btnConnect.text = if (connected) "Disconnect" else "Connect"
    btnConnectionSettings.text = if (connectionPanel.visibility == View.VISIBLE) "Hide settings" else "Connection"
    btnConnect.isEnabled = true
    btnSend.isEnabled = connected && !working
    btnStop.isEnabled = working
    input.isEnabled = connected
    host.isEnabled = !local.isChecked
    port.isEnabled = !local.isChecked
    modelSpinner.isEnabled = connected
    modeSpinner.isEnabled = connected
    refreshStatus()
  }

  private fun refreshStatus() {
    if (!connected) {
      if (status.text != "Connection failed") status.text = "Not connected"
      return
    }
    val session = engine.session
    val model = modelChoices.getOrNull(modelSpinner.selectedItemPosition)?.name ?: session?.currentModel ?: "default"
    val mode = modeChoices.getOrNull(modeSpinner.selectedItemPosition)?.name ?: session?.currentMode ?: "default"
    val usage = if (usedTokens != null && contextSize != null) " · $usedTokens/$contextSize tokens" else ""
    val prefix = if (working) "Running" else "Connected"
    status.text = "$prefix · $model · $mode$usage"
  }

  private fun resolvePermission(result: JSONObject) {
    val resolver = permissionResolver ?: return
    permissionResolver = null
    val dialog = permissionDialog
    permissionDialog = null
    runCatching { dialog?.dismiss() }
    resolver(result)
  }

  private fun optionLabel(option: JSONObject): String {
    val name = option.optString("name")
    if (name.isNotBlank()) return name
    val kind = option.optString("kind").replace('_', ' ')
    if (kind.isNotBlank()) return kind.replaceFirstChar { it.uppercase() }
    return option.optString("optionId").ifBlank { "Option" }
  }

  private suspend fun askPermission(params: JSONObject): JSONObject =
    suspendCancellableCoroutine { cont ->
      val tool = params.optJSONObject("toolCall")
      val title = tool?.optString("title").orEmpty().ifBlank { "Tool call" }
      val kind = tool?.optString("kind").orEmpty()
      val command = tool?.optJSONObject("rawInput")?.optString("CommandLine").orEmpty()
      val options = params.optJSONArray("options") ?: JSONArray()
      val optionList = (0 until options.length()).mapNotNull { options.optJSONObject(it) }
      if (optionList.isEmpty()) {
        if (cont.isActive) cont.resume(cancelledOutcome())
        return@suspendCancellableCoroutine
      }

      val reject = optionList.firstOrNull { it.optString("kind").startsWith("reject") }

      runOnUiThread {
        resolvePermission(cancelledOutcome())
        val done = AtomicBoolean(false)
        permissionResolver = { result ->
          if (done.compareAndSet(false, true) && cont.isActive) cont.resume(result)
        }

        val message = buildString {
          append(title)
          if (command.isNotBlank() && !title.contains(command)) append("\n\n$command")
          if (kind.isNotBlank()) append("\n\nKind: $kind")
        }

        val container = android.widget.LinearLayout(this).apply {
          orientation = android.widget.LinearLayout.VERTICAL
          setPadding(48, 16, 48, 16)
        }
        optionList.forEach { option ->
          container.addView(Button(this).apply {
            text = optionLabel(option)
            isAllCaps = false
            setOnClickListener {
              resolvePermission(selectedOutcome(option.optString("optionId")))
            }
          })
        }
        if (reject == null) {
          container.addView(Button(this).apply {
            text = "Reject"
            isAllCaps = false
            setOnClickListener { resolvePermission(cancelledOutcome()) }
          })
        }

        val dialog = AlertDialog.Builder(this)
          .setTitle("Permission required")
          .setMessage(message)
          .setView(container)
          .setOnCancelListener { resolvePermission(cancelledOutcome()) }
          .create()
        permissionDialog = dialog
        dialog.show()
      }
    }

  private fun selectedOutcome(optionId: String): JSONObject =
    JSONObject().put("outcome", JSONObject().put("outcome", "selected").put("optionId", optionId))

  private fun cancelledOutcome(): JSONObject =
    JSONObject().put("outcome", JSONObject().put("outcome", "cancelled"))

  private fun showSetup(error: String?) {
    val cmd = "export PATH=\"\$HOME/.local/bin:\$PREFIX/bin:\$PATH\"\n" +
      "export SHELL=\"\$PREFIX/bin/bash\"\n" +
      "[ -f \"\$PREFIX/lib/libtermux-exec.so\" ] && export LD_PRELOAD=\"\$PREFIX/lib/libtermux-exec.so\"\n" +
      "mkdir -p ~/.gemini/antigravity-cli\n" +
      "[ -f ~/.gemini/antigravity-cli/settings.json ] && cp ~/.gemini/antigravity-cli/settings.json ~/.gemini/antigravity-cli/settings.json.bak\n" +
      "cat > ~/.gemini/antigravity-cli/settings.json <<'EOF'\n" +
      "{\"enableTerminalSandbox\": false, \"agentMode\": \"accept-edits\"}\n" +
      "EOF\n" +
      "\"\$SHELL\" -lc 'echo shell-ok'\n" +
      "agy acp --login\n" +
      "socat TCP-LISTEN:8765,bind=127.0.0.1,reuseaddr,fork EXEC:\"\$HOME/.local/bin/agy acp\""
    val message = buildString {
      if (!error.isNullOrBlank()) append("Error: $error\n\n")
      append("The official engine runs the real Antigravity CLI (agy) and talks ACP.\n\n")
      if (local.isChecked) {
        append("Local Debian mode needs no Termux relay and uses Debian's /bin/bash, so shell commands work. Either enter a Gemini API key above, or open Debian sandbox and run `agy acp --login` in the command box to use Google sign-in.\n")
      } else {
        append("In Termux (stop the old relay with Ctrl+C first):\n")
        append(cmd)
        append("\n\nThen Connect to 127.0.0.1:8765.\n")
        append("The settings file disables the CLI terminal sandbox; Android/Termux cannot create it, which makes shell commands fail with permission denied. The LD_PRELOAD line lets the CLI spawn Termux binaries under Android's exec restrictions. If settings.json already has custom keys, merge these two keys instead of overwriting it. The shell-ok check must print shell-ok before you start socat.\n")
        append("agy acp --login uses your Google account. Alternatively enter a Gemini API key above or set GEMINI_API_KEY in Termux.")
      }
    }
    AlertDialog.Builder(this)
      .setTitle("Official CLI engine")
      .setMessage(message)
      .setPositiveButton("Copy commands") { _, _ ->
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Antigravity CLI setup", cmd))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
      }
      .setNegativeButton("Close", null)
      .show()
  }
}
