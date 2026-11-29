package com.antigravity.app.acp

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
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
import com.antigravity.app.data.GithubApi
import com.antigravity.app.data.defaultClient
import com.antigravity.app.github.GithubActivity
import com.antigravity.app.github.GitRepoHelper
import com.antigravity.app.github.GitRepoInfo
import com.antigravity.app.sandbox.Debian
import com.antigravity.app.util.Markdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

  // Git & GitHub Toolbar
  private lateinit var gitRepoBar: LinearLayout
  private lateinit var tvRepoName: TextView
  private lateinit var tvGitBranch: TextView
  private lateinit var tvGitStatus: TextView
  private lateinit var btnGitTools: Button

  // Chat stream views
  private lateinit var chatContainer: LinearLayout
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

  // Input & Send
  private lateinit var input: EditText
  private lateinit var btnSend: Button
  private lateinit var btnStop: Button

  // Active AI message bubble tracking for live streaming
  private var activeAiBubbleView: View? = null
  private var activeAiTextView: TextView? = null
  private val activeAiBuffer = StringBuilder()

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
  private var currentGitInfo: GitRepoInfo? = null

  private val prefs by lazy { getSharedPreferences("acp_settings", Context.MODE_PRIVATE) }
  private val ghPrefs by lazy { getSharedPreferences("github_settings", Context.MODE_PRIVATE) }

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

    // Git Repo Bar
    gitRepoBar = findViewById(R.id.git_repo_bar)
    tvRepoName = findViewById(R.id.tv_repo_name)
    tvGitBranch = findViewById(R.id.tv_git_branch)
    tvGitStatus = findViewById(R.id.tv_git_status)
    btnGitTools = findViewById(R.id.btn_git_tools)

    btnConnectionSettings.setOnClickListener {
      connectionPanel.visibility = if (connectionPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
      refreshUi()
    }

    btnNew = findViewById(R.id.btn_new)
    btnSetup = findViewById(R.id.btn_setup)
    btnClear = findViewById(R.id.btn_clear)

    chatContainer = findViewById(R.id.chat_container)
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
      chatContainer.removeAllViews()
      finalizeAiBubble()
      flush()
    }

    btnSend.setOnClickListener {
      val text = input.text.toString().trim()
      if (text.isEmpty() || !connected || working) return@setOnClickListener
      input.text.clear()
      addUserMessageBubble(text)
      working = true
      refreshUi()
      lifecycleScope.launch(Dispatchers.IO) {
        try {
          engine.prompt(text)
        } catch (e: Exception) {
          runOnUiThread {
            appendLine("[error] ${e.message}")
            finalizeAiBubble()
            working = false
            refreshUi()
          }
        }
      }
    }

    btnStop.setOnClickListener {
      resolvePermission(cancelledOutcome())
      engine.cancel()
      working = false
      finalizeAiBubble()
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

    setupGitRepoFeatures()
    refreshGitInfo()
    refreshUi()
  }

  override fun onResume() {
    super.onResume()
    refreshGitInfo()
  }

  override fun onDestroy() {
    resolvePermission(cancelledOutcome())
    engine.close()
    super.onDestroy()
  }

  private fun setupGitRepoFeatures() {
    btnGitTools.setOnClickListener { showGitToolsDialog("status") }
    gitRepoBar.setOnClickListener { showGitToolsDialog("status") }

    // Quick Action Chips
    findViewById<View>(R.id.chip_git_status)?.setOnClickListener {
      runDirectGitCommand("status --short")
    }
    findViewById<View>(R.id.chip_git_diff)?.setOnClickListener {
      showGitToolsDialog("status")
    }
    findViewById<View>(R.id.chip_git_log)?.setOnClickListener {
      showGitToolsDialog("log")
    }
    findViewById<View>(R.id.chip_review_diff)?.setOnClickListener {
      setPromptOrSend("Please review our uncommitted changes in git diff. Summarize key modifications, point out any bugs or code quality issues, and suggest improvements.")
    }
    findViewById<View>(R.id.chip_commit_push)?.setOnClickListener {
      setPromptOrSend("Please stage relevant modified files, draft a clear commit message adhering to Conventional Commits, commit the changes, and push to the remote branch.")
    }
    findViewById<View>(R.id.chip_create_pr)?.setOnClickListener {
      setPromptOrSend("Please prepare a detailed GitHub Pull Request for this branch: include a clear title, problem summary, list of changes, and verification steps.")
    }
    findViewById<View>(R.id.chip_git_pull)?.setOnClickListener {
      setPromptOrSend("Please run git pull to synchronize with the remote branch and check if there are any merge conflicts.")
    }
    findViewById<View>(R.id.chip_actions_ci)?.setOnClickListener {
      showGitToolsDialog("actions")
    }
    findViewById<View>(R.id.chip_repo_tour)?.setOnClickListener {
      setPromptOrSend("Please provide an architectural overview of this repository: directory structure, key components, frameworks used, and how to build and test the project.")
    }
  }

  private fun setPromptOrSend(prompt: String) {
    input.setText(prompt)
    input.setSelection(prompt.length)
    input.requestFocus()
    if (connected && !working) {
      Toast.makeText(this, "Prompt ready. Tap Send to dispatch to agent.", Toast.LENGTH_SHORT).show()
    }
  }

  private fun refreshGitInfo() {
    val selectedCwd = cwd.text.toString().trim()
    val basic = GitRepoHelper.inspect(this, selectedCwd)
    currentGitInfo = basic

    if (!basic.isRepo) {
      tvRepoName.text = "📁 ${basic.repoName}"
      tvGitBranch.text = "no git repo"
      tvGitStatus.text = "● init/clone"
      tvGitStatus.setTextColor(getColor(R.color.git_dirty_amber))
      return
    }

    tvRepoName.text = if (basic.hasGitHubRemote) "GitHub: ${basic.githubSlug}" else "📁 ${basic.repoName}"
    tvGitBranch.text = "⎇ ${basic.branch ?: "main"}"

    lifecycleScope.launch {
      val live = GitRepoHelper.getLiveGitStatus(this@AcpActivity, selectedCwd)
      currentGitInfo = live
      tvGitBranch.text = "⎇ ${live.branch ?: "main"}"
      if (live.isClean) {
        tvGitStatus.text = "● Clean"
        tvGitStatus.setTextColor(getColor(R.color.git_clean_green))
      } else {
        tvGitStatus.text = "● ${live.modifiedCount + live.untrackedCount} changed"
        tvGitStatus.setTextColor(getColor(R.color.git_dirty_amber))
      }
    }
  }

  private fun runDirectGitCommand(gitArgs: String) {
    val selectedCwd = cwd.text.toString().trim()
    lifecycleScope.launch {
      val res = GitRepoHelper.runGitCommand(this@AcpActivity, selectedCwd, gitArgs)
      val output = res.second.ifBlank { "(empty output)" }
      addToolCard("git $gitArgs (exit ${res.first})", output)
      refreshGitInfo()
    }
  }

  /**
   * Adds the user's command to the chat in a Yellow Box aligned to the right.
   */
  private fun addUserMessageBubble(commandText: String) {
    if (streamMode.isNotEmpty()) chatLog.append("\n")
    streamMode = ""
    chatLog.append("You: ").append(commandText).append("\n")

    val view = layoutInflater.inflate(R.layout.item_chat_user, chatContainer, false)
    val tvText = view.findViewById<TextView>(R.id.tv_user_text)
    val tvTime = view.findViewById<TextView>(R.id.tv_user_time)

    tvText.text = commandText
    val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
    tvTime.text = sdf.format(Date())

    chatContainer.addView(view)
    chatScroll.post { chatScroll.smoothScrollTo(0, chatContainer.bottom) }
  }

  /**
   * Appends streaming AI response chunk to the Blue Box aligned to the left.
   */
  private fun appendAiText(chunk: String) {
    if (chunk.isEmpty()) return
    activeAiBuffer.append(chunk)
    chatLog.append(chunk)

    if (activeAiTextView == null) {
      val view = layoutInflater.inflate(R.layout.item_chat_ai, chatContainer, false)
      val tvText = view.findViewById<TextView>(R.id.tv_ai_text)
      val tvModel = view.findViewById<TextView>(R.id.tv_ai_model)
      val btnCopy = view.findViewById<TextView>(R.id.btn_ai_copy)

      val modelName = modelChoices.getOrNull(modelSpinner.selectedItemPosition)?.name
        ?: engine.session?.currentModel
      if (!modelName.isNullOrBlank()) {
        tvModel.text = "· $modelName"
      }

      btnCopy.setOnClickListener {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("AI response", tvText.text))
        Toast.makeText(this, "Copied response to clipboard", Toast.LENGTH_SHORT).show()
      }

      tvText.text = activeAiBuffer.toString()
      chatContainer.addView(view)
      activeAiBubbleView = view
      activeAiTextView = tvText
    } else {
      activeAiTextView?.text = activeAiBuffer.toString()
    }

    chatScroll.post { chatScroll.smoothScrollTo(0, chatContainer.bottom) }
  }

  /**
   * Finalizes the current AI blue bubble by parsing Markdown and setting up click handlers.
   */
  private fun finalizeAiBubble() {
    val tv = activeAiTextView
    if (tv != null) {
      val full = activeAiBuffer.toString()
      if (full.isNotEmpty()) {
        try {
          tv.text = Markdown.toSpan(full)
          tv.movementMethod = LinkMovementMethod.getInstance()
        } catch (_: Exception) {
          tv.text = full
        }
      }
    }
    activeAiBubbleView = null
    activeAiTextView = null
    activeAiBuffer.setLength(0)
  }

  /**
   * Adds a compact tool or git action execution card into the chat transcript.
   */
  private fun addToolCard(title: String, detail: String?) {
    val view = layoutInflater.inflate(R.layout.item_chat_tool, chatContainer, false)
    val tvTitle = view.findViewById<TextView>(R.id.tv_tool_title)
    val tvDetail = view.findViewById<TextView>(R.id.tv_tool_detail)

    tvTitle.text = title
    if (!detail.isNullOrBlank()) {
      tvDetail.text = detail
      tvDetail.visibility = View.VISIBLE
    }

    chatContainer.addView(view)
    chatScroll.post { chatScroll.smoothScrollTo(0, chatContainer.bottom) }
  }

  private fun showGitToolsDialog(initialTab: String = "status") {
    val selectedCwd = cwd.text.toString().trim()
    val info = currentGitInfo ?: GitRepoHelper.inspect(this, selectedCwd)

    val view = layoutInflater.inflate(R.layout.dialog_git_tools, null)
    val tvRepoName = view.findViewById<TextView>(R.id.dialog_repo_name)
    val tvRepoRemote = view.findViewById<TextView>(R.id.dialog_repo_remote)
    val btnOpenWeb = view.findViewById<Button>(R.id.btn_dialog_open_web)
    val tvOutput = view.findViewById<TextView>(R.id.dialog_tool_output)

    val btnStatus = view.findViewById<Button>(R.id.btn_tool_status)
    val btnLog = view.findViewById<Button>(R.id.btn_tool_log)
    val btnBranches = view.findViewById<Button>(R.id.btn_tool_branches)
    val btnActions = view.findViewById<Button>(R.id.btn_tool_actions)
    val btnTerminal = view.findViewById<Button>(R.id.btn_tool_terminal)

    val terminalRow = view.findViewById<LinearLayout>(R.id.terminal_input_row)
    val etGitCmd = view.findViewById<EditText>(R.id.et_git_command)
    val btnGitRun = view.findViewById<Button>(R.id.btn_git_run)

    val btnAiReview = view.findViewById<Button>(R.id.btn_dialog_ai_review)
    val btnCopy = view.findViewById<Button>(R.id.btn_dialog_copy)
    val btnClose = view.findViewById<Button>(R.id.btn_dialog_close)

    tvRepoName.text = "📁 ${info.repoName} (⎇ ${info.branch ?: "main"})"
    tvRepoRemote.text = if (info.hasGitHubRemote) "GitHub: ${info.githubSlug}" else (info.remoteUrl ?: "Local: ${info.cwd}")

    if (info.hasGitHubRemote && info.githubWebUrl != null) {
      btnOpenWeb.visibility = View.VISIBLE
      btnOpenWeb.setOnClickListener {
        runCatching {
          startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.githubWebUrl)))
        }.onFailure {
          Toast.makeText(this, "Could not open browser", Toast.LENGTH_SHORT).show()
        }
      }
    }

    var currentContent = ""
    val dialog = AlertDialog.Builder(this)
      .setTitle("Git & GitHub Tools")
      .setView(view)
      .create()

    fun loadStatusDiff() {
      terminalRow.visibility = View.GONE
      tvOutput.text = "Fetching git status and diff..."
      lifecycleScope.launch {
        val diff = GitRepoHelper.getGitDiff(this@AcpActivity, selectedCwd)
        val statusRes = GitRepoHelper.getLiveGitStatus(this@AcpActivity, selectedCwd)
        val summary = buildString {
          append("=== GIT STATUS ===\n")
          append(if (statusRes.isClean) "Working directory clean.\n" else statusRes.rawStatus + "\n")
          append("\n=== GIT DIFF (HEAD) ===\n")
          append(diff)
        }
        currentContent = summary
        tvOutput.text = summary
      }
    }

    fun loadLog() {
      terminalRow.visibility = View.GONE
      tvOutput.text = "Loading recent commits..."
      lifecycleScope.launch {
        val log = GitRepoHelper.getGitLog(this@AcpActivity, selectedCwd, 15)
        currentContent = log
        tvOutput.text = log
      }
    }

    fun loadBranches() {
      terminalRow.visibility = View.GONE
      tvOutput.text = "Loading branches..."
      lifecycleScope.launch {
        val branches = GitRepoHelper.getGitBranches(this@AcpActivity, selectedCwd)
        currentContent = branches
        tvOutput.text = branches
      }
    }

    fun loadActions() {
      terminalRow.visibility = View.GONE
      val pat = ghPrefs.getString("pat", null)
      if (pat.isNullOrBlank()) {
        tvOutput.text = "No GitHub PAT saved.\n\nTo view and dispatch GitHub Actions workflows, save a token in GitHub Actions (PAT) screen."
        btnAiReview.text = "Open GitHub PAT"
        btnAiReview.setOnClickListener {
          dialog.dismiss()
          startActivity(Intent(this@AcpActivity, GithubActivity::class.java))
        }
        return
      }

      val owner = info.githubOwner
      val repo = info.githubRepo
      if (owner.isNullOrBlank() || repo.isNullOrBlank()) {
        tvOutput.text = "This repository does not have a GitHub remote origin URL configured."
        return
      }

      tvOutput.text = "Fetching GitHub Actions workflow runs for $owner/$repo..."
      lifecycleScope.launch {
        try {
          val api = GithubApi(defaultClient(), pat.trim())
          val runs = api.listRuns(owner, repo)
          if (runs.isEmpty()) {
            tvOutput.text = "No recent GitHub Actions workflow runs found for $owner/$repo."
            currentContent = tvOutput.text.toString()
          } else {
            val sb = StringBuilder("Recent GitHub Actions Runs for $owner/$repo:\n\n")
            runs.forEach { r ->
              val icon = when (r.conclusion) {
                "success" -> "✔"
                "failure" -> "✖"
                "cancelled" -> "⊘"
                else -> if (r.status == "in_progress") "⏳" else "●"
              }
              sb.append("$icon #${r.id} ${r.name ?: "workflow"}\n")
              sb.append("   Status: ${r.status}${if (!r.conclusion.isNullOrBlank()) " (${r.conclusion})" else ""}\n")
              if (!r.createdAt.isNullOrBlank()) sb.append("   Date: ${r.createdAt}\n")
              if (!r.htmlUrl.isNullOrBlank()) sb.append("   URL: ${r.htmlUrl}\n")
              sb.append("\n")
            }
            currentContent = sb.toString()
            tvOutput.text = currentContent
          }
        } catch (e: Exception) {
          tvOutput.text = "GitHub API Error: ${e.message}"
        }
      }
    }

    fun loadTerminal() {
      terminalRow.visibility = View.VISIBLE
      tvOutput.text = "Type a git command above and tap Run (e.g. status, checkout -b new-branch, log -3)."
      btnGitRun.setOnClickListener {
        val cmd = etGitCmd.text.toString().trim()
        if (cmd.isBlank()) return@setOnClickListener
        tvOutput.text = "Running: git $cmd ..."
        lifecycleScope.launch {
          val (code, out) = GitRepoHelper.runGitCommand(this@AcpActivity, selectedCwd, cmd)
          val result = "Command: git $cmd (exit code $code)\n\n${out.ifBlank { "(empty output)" }}"
          currentContent = result
          tvOutput.text = result
          refreshGitInfo()
        }
      }
    }

    btnStatus.setOnClickListener { loadStatusDiff() }
    btnLog.setOnClickListener { loadLog() }
    btnBranches.setOnClickListener { loadBranches() }
    btnActions.setOnClickListener { loadActions() }
    btnTerminal.setOnClickListener { loadTerminal() }

    btnAiReview.setOnClickListener {
      if (currentContent.isNotBlank()) {
        val prompt = "Please review this git information for repository ${info.repoName}:\n\n${currentContent.take(1800)}"
        setPromptOrSend(prompt)
        dialog.dismiss()
      } else {
        Toast.makeText(this, "No content to review", Toast.LENGTH_SHORT).show()
      }
    }

    btnCopy.setOnClickListener {
      val cm = getSystemService(ClipboardManager::class.java)
      cm.setPrimaryClip(ClipData.newPlainText("Git output", tvOutput.text))
      Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    btnClose.setOnClickListener { dialog.dismiss() }

    when (initialTab) {
      "log" -> loadLog()
      "branches" -> loadBranches()
      "actions" -> loadActions()
      "terminal" -> loadTerminal()
      else -> loadStatusDiff()
    }

    dialog.show()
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
        refreshGitInfo()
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
    finalizeAiBubble()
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
        addToolCard("⚙️ [${kind}] ${event.title}", event.detail)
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
        finalizeAiBubble()
        refreshGitInfo()
        refreshUi()
      }
      is AcpEvent.Error -> {
        appendLine("[error] ${event.message}")
        working = false
        finalizeAiBubble()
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
    if (kind == "thought") {
      val target = thinkingLog
      if (streamMode != kind) {
        if (streamMode.isNotEmpty()) target.append("\n")
        streamMode = kind
      }
      target.append(text)
      flush()
    } else {
      appendAiText(text)
    }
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
    thoughts.text = thinkingLog.toString()
    activityMessages.text = activityLog.toString()
    when (activeTab) {
      "thinking" -> thinkingScroll.smoothScrollTo(0, thoughts.bottom)
      "activity" -> activityScroll.smoothScrollTo(0, activityMessages.bottom)
      else -> chatScroll.smoothScrollTo(0, chatContainer.bottom)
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
