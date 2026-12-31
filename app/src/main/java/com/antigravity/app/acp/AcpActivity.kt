package com.antigravity.app.acp

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.antigravity.app.R
import com.antigravity.app.background.BackgroundRunner
import com.antigravity.app.data.Attachments
import com.antigravity.app.data.AuthRepository
import com.antigravity.app.data.ChatAttachment
import com.antigravity.app.data.GithubApi
import com.antigravity.app.data.OpenRouterApi
import com.antigravity.app.data.OpenRouterMessage
import com.antigravity.app.data.ProjectsStore
import com.antigravity.app.data.defaultClient
import com.antigravity.app.github.GitRepoHelper
import com.antigravity.app.github.GitRepoInfo
import com.antigravity.app.github.GithubActivity
import com.antigravity.app.sandbox.Debian
import com.antigravity.app.sandbox.DebianActivity
import com.antigravity.app.ui.AppSheet
import com.antigravity.app.ui.SystemBars
import com.antigravity.app.util.Markdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AcpActivity : AppCompatActivity() {
  private val engine = AcpEngine()
  private val activityLog = StringBuilder()

  // Header & Chrome
  private lateinit var btnBack: TextView
  private lateinit var tvHeaderTitle: TextView
  private lateinit var status: TextView
  private lateinit var tvSpend: TextView
  private lateinit var btnSessions: TextView
  private lateinit var btnConnectionSettings: TextView

  // Connection Panel
  private lateinit var connectionPanel: LinearLayout
  private lateinit var host: EditText
  private lateinit var port: EditText
  private lateinit var apiKey: EditText
  private lateinit var openRouterKey: EditText
  private lateinit var cwd: EditText
  private lateinit var local: CheckBox
  private lateinit var btnConnect: Button
  private lateinit var btnSetup: Button

  // Git & GitHub Toolbar
  private lateinit var gitRepoBar: LinearLayout
  private lateinit var tvRepoName: TextView
  private lateinit var tvGitBranch: TextView
  private lateinit var tvGitStatus: TextView
  private lateinit var btnGitTools: TextView

  // Transcript & Hero
  private lateinit var chatScroll: ScrollView
  private lateinit var emptyHero: LinearLayout
  private lateinit var heroTitle: TextView
  private lateinit var heroSub: TextView
  private lateinit var suggestBox: LinearLayout
  private lateinit var chatContainer: LinearLayout
  private lateinit var messages: TextView
  private lateinit var scrollPill: TextView

  // Inline Slots
  private lateinit var permSlot: LinearLayout
  private lateinit var typingSlot: LinearLayout
  private val typingAnims = mutableListOf<ObjectAnimator>()

  // Unified Composer Pill
  private lateinit var composerCard: LinearLayout
  private lateinit var input: EditText
  private lateinit var btnPalette: TextView
  private lateinit var btnGitQuick: TextView
  private lateinit var chipMode: TextView
  private lateinit var chipEffort: TextView
  private lateinit var chipModel: TextView
  private lateinit var btnSend: TextView

  // Attachments
  private lateinit var attachScroll: HorizontalScrollView
  private lateinit var attachSlot: LinearLayout
  private lateinit var btnAttach: TextView
  private val pendingAttachments = mutableListOf<ChatAttachment>()
  private var attaching = false

  private val attachPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    if (!uris.isNullOrEmpty()) addAttachments(uris)
  }

  // Session & Streaming State
  private lateinit var currentSession: StoredAcpSession
  private var needsContextSeed = false

  private var activeAiItem: ChatItem? = null
  private var activeAiTextView: TextView? = null

  private var activeThoughtItem: ChatItem? = null
  private var activeThoughtView: View? = null

  private val toolViewsById = mutableMapOf<String, Pair<ChatItem, View>>()

  private var connected = false
  private var connecting = false
  private var switchingSession = false
  private var working = false
  private var sandboxRecoveryAttempted = false
  private var pinnedBottom = true
  private var progScroll = false
  private var lastScrollY = 0

  private var modelChoices: List<AcpChoice> = emptyList()
  private var openCodeCatalogChoices: List<AcpChoice> = emptyList()
  private var autoFallbackAttempted = false
  private var openRouterMode = false
  private var openRouterModel: String? = null
  private lateinit var engineToggle: Button
  private val openRouterApi = OpenRouterApi(defaultClient())
  private var modeChoices: List<AcpChoice> = emptyList()
  private var effortChoices: List<AcpChoice> = emptyList()
  private var extraOptions: List<AcpOption> = emptyList()
  private var availableCommands: List<AcpCommand> = emptyList()
  private var selectedModelId: String? = null
  private var selectedModeId: String? = null
  private var selectedEffortId: String? = null
  private var usedTokens: Long? = null
  private var contextSize: Long? = null
  private var sessionCost: String? = null

  private var permissionResolver: ((JSONObject) -> Unit)? = null
  private var currentGitInfo: GitRepoInfo? = null

  private val prefs by lazy { getSharedPreferences("acp_settings", Context.MODE_PRIVATE) }
  private val ghPrefs by lazy { getSharedPreferences("github_settings", Context.MODE_PRIVATE) }
  private val authRepo by lazy { AuthRepository(this) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_acp)
    SystemBars.apply(this)

    bindViews()
    initConnectionFields()
    initSession(savedInstanceState)
    setupScrollAndTyping()
    setupComposerAndHeader()
    setupGitRepoFeatures()
    refreshGitInfo()
    refreshUi()

    // Auto-connect only when the selected engine is ready. Requiring agy
    // here prevented an already-installed OpenCode engine from auto-starting.
    val selectedEngineReady = if (engineValue() == "opencode") {
      Debian.opencodeReady(this)
    } else {
      Debian.probeOk(this) && Debian.agyReady(this)
    }
    if (local.isChecked && selectedEngineReady) {
      connectionPanel.visibility = View.GONE
      connect(resumeId = currentSession.acpSessionId)
    }
  }

  private fun bindViews() {
    btnBack = findViewById(R.id.btn_back)
    tvHeaderTitle = findViewById(R.id.tv_header_title)
    status = findViewById(R.id.status)
    tvSpend = findViewById(R.id.tv_spend)
    btnSessions = findViewById(R.id.btn_sessions)
    btnConnectionSettings = findViewById(R.id.btn_connection_settings)

    connectionPanel = findViewById(R.id.connection_panel)
    host = findViewById(R.id.host)
    port = findViewById(R.id.port)
    apiKey = findViewById(R.id.apikey)
    openRouterKey = findViewById(R.id.openrouter_key)
    engineToggle = findViewById(R.id.engine_toggle)
    engineToggle.setOnClickListener { toggleEngine() }
    cwd = findViewById(R.id.cwd)
    local = findViewById(R.id.local_debian)
    btnConnect = findViewById(R.id.btn_connect)
    btnSetup = findViewById(R.id.btn_setup)

    gitRepoBar = findViewById(R.id.git_repo_bar)
    tvRepoName = findViewById(R.id.tv_repo_name)
    tvGitBranch = findViewById(R.id.tv_git_branch)
    tvGitStatus = findViewById(R.id.tv_git_status)
    btnGitTools = findViewById(R.id.btn_git_tools)

    chatScroll = findViewById(R.id.chat_scroll)
    emptyHero = findViewById(R.id.empty_hero)
    heroTitle = findViewById(R.id.hero_title)
    heroSub = findViewById(R.id.hero_sub)
    suggestBox = findViewById(R.id.suggest_box)
    chatContainer = findViewById(R.id.chat_container)
    messages = findViewById(R.id.messages)
    scrollPill = findViewById(R.id.scroll_pill)

    permSlot = findViewById(R.id.perm_slot)
    typingSlot = findViewById(R.id.typing_slot)

    composerCard = findViewById(R.id.composer_card)
    input = findViewById(R.id.input)
    btnPalette = findViewById(R.id.btn_palette)
    btnGitQuick = findViewById(R.id.btn_git_quick)
    chipMode = findViewById(R.id.chip_mode)
    chipEffort = findViewById(R.id.chip_effort)
    chipModel = findViewById(R.id.chip_model)
    btnSend = findViewById(R.id.btn_send)

    attachScroll = findViewById(R.id.attach_scroll)
    attachSlot = findViewById(R.id.attach_slot)
    btnAttach = findViewById(R.id.btn_attach)
  }

  private fun initConnectionFields() {
    host.setText(prefs.getString("host", "127.0.0.1"))
    port.setText(prefs.getString("port", "8765"))
    val acpKey = prefs.getString("api_key", "").orEmpty()
    apiKey.setText(acpKey.ifBlank { authRepo.getApiKey().orEmpty() })
    openRouterKey.setText(authRepo.getOpenRouterApiKey().orEmpty())
    updateEngineToggle()
    val requestedCwd = intent.getStringExtra("cwd") ?: prefs.getString("cwd", "/root/project") ?: "/root/project"
    val legacyTermux = ProjectsStore.isTermuxPath(requestedCwd)
    val savedCwd = ProjectsStore.remapLegacyPath(requestedCwd)
    cwd.setText(savedCwd)

    val usesDebianWorkspace = savedCwd == "/root/project" || savedCwd.startsWith("/root/project/")
    val intentLocal = if (intent.hasExtra("local_debian")) intent.getBooleanExtra("local_debian", false) else null

    // The built-in Debian sandbox is the only runtime the app can fully
    // configure (enableTerminalSandbox=false, /bin/bash). The Termux relay
    // fails every run_command under Android's exec restrictions, so a fresh
    // install — and any legacy Termux workspace — starts in the sandbox.
    val modeMigrated = prefs.getBoolean("workspace_mode_local_default", false)
    var useLocal = intentLocal ?: (prefs.getBoolean("local_debian", true) || usesDebianWorkspace)
    if (legacyTermux) useLocal = true
    if (intentLocal == null && !modeMigrated) {
      if (!prefs.contains("local_debian")) useLocal = true
      prefs.edit().putBoolean("workspace_mode_local_default", true).apply()
    }
    local.isChecked = useLocal

    val cwdText = cwd.text.toString().trim()
    if (local.isChecked && (cwdText.isBlank() || !(cwdText == "/root/project" || cwdText.startsWith("/root/project/")))) {
      cwd.setText("/root/project")
    }
    prefs.edit()
      .putBoolean("local_debian", local.isChecked)
      .putString("cwd", cwd.text.toString().trim())
      .apply()

    local.setOnCheckedChangeListener { _, checked ->
      prefs.edit().putBoolean("local_debian", checked).apply()
      val current = cwd.text.toString().trim()
      if (checked) {
        if (!current.startsWith("/root")) cwd.setText("/root/project")
      } else {
        if (current == "/root" || current.startsWith("/root/project")) {
          cwd.setText("/data/data/com.termux/files/home")
        }
      }
      prefs.edit().putString("cwd", cwd.text.toString().trim()).apply()
      refreshUi()
    }

    btnConnect.setOnClickListener {
      if (connected) disconnect() else connect(resumeId = currentSession.acpSessionId)
    }
    btnSetup.setOnClickListener { showSetup(null) }
  }

  private fun initSession(savedInstanceState: Bundle?) {
    openRouterMode = prefs.getBoolean("openrouter_mode", false)
    openRouterModel = prefs.getString("openrouter_model", null)
    val activeCwd = AcpSessionStore.workspaceKey(cwd.text.toString())
    cwd.setText(activeCwd)
    val savedSessionId = savedInstanceState?.getString("active_acp_session_id")
    val requestedId = savedSessionId ?: intent.getStringExtra("session_id")
    val forceNewChat = intent.getBooleanExtra("new_chat", false) &&
      savedSessionId.isNullOrBlank() && intent.getStringExtra("session_id").isNullOrBlank()
    val loaded = when {
      forceNewChat -> null
      !requestedId.isNullOrBlank() -> {
        val candidate = AcpSessionStore.load(this, requestedId)
        candidate?.takeIf { sameWorkspace(it.cwd, activeCwd) } ?: run {
          if (candidate != null) {
            Toast.makeText(this, "That chat belongs to another workspace. A fresh chat was opened.", Toast.LENGTH_LONG).show()
          }
          null
        }
      }
      else -> AcpSessionStore.latestForCwd(this, activeCwd)
    }
    currentSession = loaded ?: StoredAcpSession(cwd = activeCwd, engine = engineValue())
    if (forceNewChat) AcpSessionStore.save(this, currentSession)
    selectedModelId = currentSession.model
    selectedModeId = currentSession.mode
    selectedEffortId = currentSession.effort
    usedTokens = currentSession.usedTokens
    contextSize = currentSession.contextSize
    sessionCost = null
    needsContextSeed = currentSession.items.isNotEmpty()
    renderStoredSession()
  }

  private fun sameWorkspace(first: String, second: String): Boolean {
    val a = AcpSessionStore.workspaceKey(first)
    val b = AcpSessionStore.workspaceKey(second)
    return a.isNotBlank() && b.isNotBlank() && a == b
  }

  /**
   * A chat is permanently bound to the workspace where it was created.
   * Preserve the old transcript, but never carry its ACP ID or local memory
   * into a different workspace.
   */
  private fun resetSessionForWorkspace(targetPath: String): Boolean {
    val targetCwd = AcpSessionStore.workspaceKey(targetPath)
    if (sameWorkspace(currentSession.cwd, targetCwd)) return false

    AcpSessionStore.save(this, currentSession)
    currentSession = StoredAcpSession(
      cwd = targetCwd,
      model = selectedModelId,
      mode = selectedModeId,
      effort = selectedEffortId,
      engine = engineValue()
    )
    needsContextSeed = false
    usedTokens = null
    contextSize = null
    sessionCost = null
    renderStoredSession()
    AcpSessionStore.save(this, currentSession)
    return true
  }

  private fun renderStoredSession() {
    chatContainer.removeAllViews()
    toolViewsById.clear()
    activeAiItem = null
    activeAiTextView = null
    activeThoughtItem = null
    activeThoughtView = null

    for (item in currentSession.items) {
      when (item.kind) {
        ChatItemKind.USER -> addUserBubbleView(item)
        ChatItemKind.AI -> addCompletedAiBubbleView(item)
        ChatItemKind.THOUGHT -> addThoughtBoxView(item, streaming = false)
        ChatItemKind.TOOL -> {
          val v = addToolCardView(item)
          toolViewsById[item.id] = item to v
        }
        ChatItemKind.PLAN -> addPlanCardView(item)
        ChatItemKind.SYSTEM -> addSystemNoteView(item)
      }
    }

    tvHeaderTitle.text = currentSession.title
    syncEmptyHero()
    syncSpendPill()
    if (currentSession.items.isNotEmpty()) {
      pinnedBottom = true
      scrollToEnd(immediate = true)
    }
  }

  private fun setupScrollAndTyping() {
    // Track manual vs programmatic scrolling + ↓ latest pill
    chatScroll.viewTreeObserver.addOnScrollChangedListener {
      val prev = lastScrollY
      val y = chatScroll.scrollY
      lastScrollY = y
      if (progScroll) return@addOnScrollChangedListener
      pinnedBottom = if (y < prev - 8) false else isAtBottom()
      syncScrollPill()
    }

    // Re-anchor to bottom when soft keyboard (adjustResize) shrinks the viewport
    chatScroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
      if ((bottom - top) != (oldBottom - oldTop) && pinnedBottom && !isFinishing && !isDestroyed) {
        chatScroll.post { scrollToEnd(immediate = true) }
      }
    }

    chatScroll.setOnTouchListener { _, ev ->
      if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
        progScroll = false
      }
      false
    }

    scrollPill.setOnClickListener {
      AppSheet.haptic(it)
      pinnedBottom = true
      syncScrollPill()
      scrollToEnd(immediate = false)
    }
    AppSheet.attachPress(scrollPill)

    buildTypingDots()
  }

  private fun buildTypingDots() {
    typingSlot.removeAllViews()
    val dotSize = AppSheet.dp(this, 6)
    val accentColor = getColor(R.color.primary)
    for (i in 0 until 3) {
      val dot = View(this).apply {
        background = GradientDrawable().apply {
          shape = GradientDrawable.OVAL
          setColor(accentColor)
        }
      }
      typingSlot.addView(dot, LinearLayout.LayoutParams(dotSize, dotSize).apply {
        marginEnd = AppSheet.dp(this@AcpActivity, 5)
      })
    }
    val label = TextView(this).apply {
      text = "thinking…"
      textSize = 11f
      setTextColor(getColor(R.color.text_secondary))
      setPadding(AppSheet.dp(this@AcpActivity, 4), 0, 0, 0)
    }
    typingSlot.addView(label)
  }

  private fun syncTyping(labelText: String? = null) {
    if (labelText != null && typingSlot.childCount >= 4) {
      (typingSlot.getChildAt(3) as? TextView)?.text = labelText
    }
    val show = working
    val vis = if (show) View.VISIBLE else View.GONE
    if (typingSlot.visibility != vis) {
      typingSlot.visibility = vis
      if (show) {
        typingAnims.forEach { it.cancel() }
        typingAnims.clear()
        for (i in 0 until 3) {
          val dot = typingSlot.getChildAt(i) ?: continue
          val bob = ObjectAnimator.ofFloat(dot, "translationY", 0f, -AppSheet.dp(this, 4).toFloat(), 0f).apply {
            duration = 650L
            startDelay = (i * 140).toLong()
            repeatCount = ValueAnimator.INFINITE
            start()
          }
          typingAnims.add(bob)
        }
      } else {
        typingAnims.forEach { it.cancel() }
        typingAnims.clear()
        for (i in 0 until 3) {
          typingSlot.getChildAt(i)?.translationY = 0f
        }
      }
    }
  }

  private fun setupComposerAndHeader() {
    btnBack.setOnClickListener {
      AppSheet.haptic(it)
      finish()
    }
    AppSheet.attachPress(btnBack)

    btnSessions.setOnClickListener {
      AppSheet.haptic(it)
      showSessionsSheet()
    }
    AppSheet.attachPress(btnSessions)

    btnConnectionSettings.setOnClickListener {
      AppSheet.haptic(it)
      connectionPanel.visibility = if (connectionPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
      refreshUi()
    }
    AppSheet.attachPress(btnConnectionSettings)

    tvSpend.setOnClickListener {
      AppSheet.haptic(it)
      showContextSheet()
    }
    AppSheet.attachPress(tvSpend)

    btnPalette.setOnClickListener {
      AppSheet.haptic(it)
      showCommandPalette()
    }
    AppSheet.attachPress(btnPalette)

    btnGitQuick.setOnClickListener {
      AppSheet.haptic(it)
      showGitToolsDialog("status")
    }
    AppSheet.attachPress(btnGitQuick)

    chipMode.setOnClickListener {
      AppSheet.haptic(it)
      showModeSheet()
    }
    AppSheet.attachPress(chipMode)

    chipEffort.setOnClickListener {
      AppSheet.haptic(it)
      showEffortSheet()
    }
    AppSheet.attachPress(chipEffort)

    chipModel.setOnClickListener {
      AppSheet.haptic(it)
      showModelSheet()
    }
    AppSheet.attachPress(chipModel)

    btnAttach.setOnClickListener {
      AppSheet.haptic(it)
      if (pendingAttachments.size >= Attachments.MAX_ATTACHMENTS) {
        Toast.makeText(this, "Up to ${Attachments.MAX_ATTACHMENTS} files per message", Toast.LENGTH_SHORT).show()
      } else {
        runCatching { attachPicker.launch(arrayOf("*/*")) }
          .onFailure { Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show() }
      }
    }
    AppSheet.attachPress(btnAttach)

    btnSend.setOnClickListener {
      AppSheet.haptic(it)
      if (working) {
        stopCurrentRun()
      } else {
        val text = input.text.toString().trim()
        val attachments = pendingAttachments.toList()
        if (text.isEmpty() && attachments.isEmpty()) return@setOnClickListener
        if (!connected) {
          Toast.makeText(this, "Connect to agent first", Toast.LENGTH_SHORT).show()
          connectionPanel.visibility = View.VISIBLE
          return@setOnClickListener
        }
        input.text.clear()
        pendingAttachments.clear()
        renderAttachTray()
        dispatchPrompt(text, attachments)
      }
    }
    AppSheet.attachPress(btnSend)

    buildEmptyHeroSuggestions()
  }

  private fun buildEmptyHeroSuggestions() {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val part = when {
      h < 5 -> "evening"
      h < 12 -> "morning"
      h < 18 -> "afternoon"
      else -> "evening"
    }
    heroTitle.text = "Good $part"

    suggestBox.removeAllViews()
    val suggestions = listOf(
      "⚡ Review uncommitted git diff" to "Review all uncommitted changes in git diff, highlight potential bugs, and suggest improvements.",
      "🤖 Explain repository architecture" to "Explain the architecture and directory structure of this repository, key modules, and build setup.",
      "🚀 Stage, commit & push changes" to "Review modified files, write a clear Conventional Commit message, commit the changes, and push to origin.",
      "🧪 Run tests & fix issues" to "Run the project checks or test suite, inspect any failures, and help resolve them."
    )
    for ((label, prompt) in suggestions) {
      val pill = TextView(this).apply {
        text = label
        textSize = 13f
        setTextColor(getColor(R.color.on_background))
        setBackgroundResource(R.drawable.bg_suggest)
        val hp = AppSheet.dp(this@AcpActivity, 16)
        val vp = AppSheet.dp(this@AcpActivity, 9)
        setPadding(hp, vp, hp, vp)
        isClickable = true
        isFocusable = true
        setOnClickListener {
          AppSheet.haptic(it)
          if (connected && !working) {
            dispatchPrompt(prompt)
          } else {
            setPromptOrSend(prompt)
          }
        }
      }
      AppSheet.attachPress(pill)
      suggestBox.addView(pill, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
      ).apply { bottomMargin = AppSheet.dp(this@AcpActivity, 8) })
    }
  }

  private fun syncEmptyHero() {
    val isEmpty = currentSession.items.isEmpty()
    emptyHero.visibility = if (isEmpty) View.VISIBLE else View.GONE
    if (isEmpty) {
      val repo = currentGitInfo?.githubSlug ?: currentGitInfo?.repoName ?: File(cwd.text.toString().trim()).name.ifBlank { "workspace" }
      heroSub.text = "How can I help with $repo today?"
    }
    syncScrollPill()
  }

  private fun syncScrollPill() {
    val show = currentSession.items.isNotEmpty() && !pinnedBottom && !isAtBottom()
    scrollPill.visibility = if (show) View.VISIBLE else View.GONE
  }

  private fun isAtBottom(): Boolean {
    val child = chatScroll.getChildAt(0) ?: return true
    val diff = child.bottom - (chatScroll.height + chatScroll.scrollY)
    return diff <= AppSheet.dp(this, 36)
  }

  private fun scrollToEnd(immediate: Boolean = false) {
    chatScroll.post {
      val child = chatScroll.getChildAt(0) ?: return@post
      val targetY = maxOf(0, child.bottom - chatScroll.height)
      progScroll = true
      if (immediate) {
        chatScroll.scrollTo(0, targetY)
      } else {
        chatScroll.smoothScrollTo(0, targetY)
      }
      lastScrollY = targetY
      chatScroll.postDelayed({ progScroll = false }, 220)
    }
  }

  // ------------------------------------------------------------------ Attachments

  private fun dp(value: Int): Int = AppSheet.dp(this, value)

  private fun shortAttachmentName(name: String): String =
    if (name.length <= 14) name else name.take(12) + "…"

  private fun addAttachments(uris: List<Uri>) {
    if (attaching) return
    attaching = true
    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        val added = mutableListOf<ChatAttachment>()
        val errors = mutableListOf<String>()
        var total = pendingAttachments.sumOf { it.size }
        for (uri in uris) {
          if (pendingAttachments.size + added.size >= Attachments.MAX_ATTACHMENTS) {
            errors.add("Up to ${Attachments.MAX_ATTACHMENTS} files per message")
            break
          }
          try {
            val attachment = Attachments.fromUri(this@AcpActivity, uri)
            if (total + attachment.size > Attachments.MAX_BATCH_BYTES) {
              File(attachment.localPath).delete()
              errors.add("Attachments exceed the 50 MB total limit")
              break
            }
            total += attachment.size
            added.add(attachment)
          } catch (e: Exception) {
            errors.add(e.message ?: "Could not read a selected file")
          }
        }
        added to errors
      }
      attaching = false
      if (result.first.isNotEmpty()) {
        pendingAttachments.addAll(result.first)
        renderAttachTray()
      }
      result.second.firstOrNull()?.let {
        Toast.makeText(this@AcpActivity, it, Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun renderAttachTray() {
    attachSlot.removeAllViews()
    val chipSize = dp(64)
    for (attachment in pendingAttachments) {
      val chip = FrameLayout(this)
      chip.layoutParams = LinearLayout.LayoutParams(chipSize, chipSize).apply {
        marginEnd = dp(8)
      }

      if (attachment.kind == ChatAttachment.Kind.IMAGE && File(attachment.localPath).isFile) {
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.clipToOutline = true
        image.background = getDrawable(R.drawable.bg_chip)
        image.load(File(attachment.localPath))
        chip.addView(image, FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.MATCH_PARENT
        ))
      } else {
        val label = TextView(this)
        label.text = "${Attachments.iconFor(attachment)}\n${shortAttachmentName(attachment.name)}"
        label.textSize = 9f
        label.gravity = Gravity.CENTER
        label.maxLines = 3
        label.setTextColor(getColor(R.color.chip_text))
        label.background = getDrawable(R.drawable.bg_chip)
        label.setPadding(dp(3), dp(3), dp(3), dp(3))
        chip.addView(label, FrameLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.MATCH_PARENT
        ))
      }

      val remove = TextView(this)
      remove.text = "✕"
      remove.contentDescription = "Remove attachment"
      remove.textSize = 11f
      remove.gravity = Gravity.CENTER
      remove.setTextColor(getColor(R.color.on_background))
      remove.background = getDrawable(R.drawable.bg_chip)
      val removeSize = dp(26)
      remove.layoutParams = FrameLayout.LayoutParams(removeSize, removeSize, Gravity.TOP or Gravity.END).apply {
        topMargin = dp(2)
        marginEnd = dp(2)
      }
      remove.setOnClickListener {
        AppSheet.haptic(it)
        pendingAttachments.remove(attachment)
        runCatching { File(attachment.localPath).delete() }
        renderAttachTray()
      }
      chip.addView(remove)

      attachSlot.addView(chip)
    }
    attachScroll.visibility = if (pendingAttachments.isEmpty()) View.GONE else View.VISIBLE
  }

  private fun renderUserAttachments(box: LinearLayout, attachments: List<ChatAttachment>) {
    box.removeAllViews()
    if (attachments.isEmpty()) {
      box.visibility = View.GONE
      return
    }
    box.visibility = View.VISIBLE
    for (attachment in attachments) {
      val file = File(attachment.localPath)
      if (attachment.kind == ChatAttachment.Kind.IMAGE && file.isFile) {
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.clipToOutline = true
        image.background = getDrawable(R.drawable.bg_chip)
        image.load(file)
        val width = dp(200)
        val height = if (attachment.width > 0 && attachment.height > 0) {
          (width.toLong() * attachment.height / attachment.width).toInt().coerceIn(dp(90), dp(260))
        } else {
          dp(150)
        }
        box.addView(image, LinearLayout.LayoutParams(width, height).apply {
          bottomMargin = dp(6)
        })
      } else {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = getDrawable(R.drawable.bg_chip)
        row.setPadding(dp(10), dp(7), dp(10), dp(7))

        val icon = TextView(this)
        icon.text = Attachments.iconFor(attachment)
        icon.textSize = 15f

        val label = TextView(this)
        label.text = "${attachment.name}\n${Attachments.humanSize(attachment.size)}"
        label.textSize = 11f
        label.maxLines = 2
        label.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        label.setTextColor(getColor(R.color.chat_user_yellow_text))

        row.addView(icon)
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
          marginStart = dp(8)
        })
        box.addView(row, LinearLayout.LayoutParams(
          dp(230),
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })
      }
    }
  }

  private fun buildPromptFiles(
    attachments: List<ChatAttachment>,
    cwdValue: String,
    useLocalDebian: Boolean
  ): List<PromptFile> {
    if (attachments.isEmpty()) return emptyList()
    val workspace = Attachments.workspaceHostDir(this, cwdValue, useLocalDebian)
    val files = mutableListOf<PromptFile>()
    for (attachment in attachments) {
      val file = File(attachment.localPath)
      if (!file.isFile) continue
      when {
        attachment.kind == ChatAttachment.Kind.IMAGE -> {
          val encoded = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
          val workspacePath = workspace?.let {
            runCatching { guestPathFor(cwdValue, Attachments.copyIntoWorkspace(attachment, it)) }.getOrNull()
          }
          files.add(PromptFile(
            attachment.name,
            attachment.mimeType,
            dataBase64 = encoded,
            workspacePath = workspacePath,
            size = attachment.size
          ))
        }
        attachment.kind == ChatAttachment.Kind.TEXT -> {
          val inline = if (attachment.size <= Attachments.TEXT_INLINE_BYTES || workspace == null) {
            Attachments.readTextCapped(file, Attachments.TEXT_INLINE_BYTES)
          } else {
            null
          }
          // Always stage text into the workspace when available so the agent can
          // edit the real file, while still inlining small content for context.
          val workspacePath = workspace?.let {
            runCatching { guestPathFor(cwdValue, Attachments.copyIntoWorkspace(attachment, it)) }.getOrNull()
          }
          files.add(PromptFile(
            attachment.name,
            attachment.mimeType,
            text = inline,
            workspacePath = workspacePath,
            size = attachment.size
          ))
        }
        workspace != null -> {
          val relative = Attachments.copyIntoWorkspace(attachment, workspace)
          files.add(PromptFile(
            attachment.name,
            attachment.mimeType,
            workspacePath = guestPathFor(cwdValue, relative),
            size = attachment.size
          ))
        }
        else -> {
          val encoded = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
          files.add(PromptFile(attachment.name, attachment.mimeType, dataBase64 = encoded, size = attachment.size))
        }
      }
    }
    return files
  }

  private fun guestPathFor(cwdValue: String, relative: String): String =
    cwdValue.trimEnd('/') + "/" + relative

  private fun dispatchPrompt(text: String, attachments: List<ChatAttachment> = emptyList()) {
    if (switchingSession) {
      input.setText(text)
      pendingAttachments.addAll(attachments)
      renderAttachTray()
      Toast.makeText(this, "Chat is switching. Your prompt was kept; send it again when ready.", Toast.LENGTH_LONG).show()
      return
    }
    val cwdValue = AcpSessionStore.workspaceKey(cwd.text.toString())
    if (!sameWorkspace(currentSession.cwd, cwdValue)) {
      val sheet = AppSheet.show(
        this,
        "Workspace changed",
        "This conversation is saved for ${currentSession.cwd}. Start a separate chat for $cwdValue? The existing conversation will remain saved."
      )
      if (sheet != null) {
        sheet.pill("Start separate chat", AppSheet.PRIMARY) {
          sheet.dismiss()
          startNewChat { dispatchPrompt(text, attachments) }
        }
        sheet.pill("Cancel", AppSheet.QUIET) {
          sheet.dismiss()
          input.setText(text)
          pendingAttachments.addAll(attachments)
          renderAttachTray()
        }
      } else {
        input.setText(text)
        pendingAttachments.addAll(attachments)
        renderAttachTray()
        Toast.makeText(this, "Start a new chat before sending to a different workspace.", Toast.LENGTH_LONG).show()
      }
      return
    }
    autoFallbackAttempted = false
    val titleSeed = text.ifBlank { attachments.firstOrNull()?.name ?: "Attachment" }
    if (currentSession.items.none { it.kind == ChatItemKind.USER } && currentSession.title == "New chat") {
      currentSession.title = AcpSessionStore.deriveTitle(titleSeed)
      tvHeaderTitle.text = currentSession.title
    }

    val userItem = ChatItem(kind = ChatItemKind.USER, text = text, attachments = attachments)
    currentSession.items.add(userItem)
    addUserBubbleView(userItem)
    syncEmptyHero()
    AcpSessionStore.save(this, currentSession)

    pinnedBottom = true
    scrollToEnd(immediate = false)

    val fallbackText = text.ifBlank { "Please inspect the attached file(s)." }
    val outboundPrompt = if (needsContextSeed) {
      needsContextSeed = false
      val ctx = AcpSessionStore.buildResumeContext(currentSession.items.dropLast(1))
      if (ctx != null) "$ctx\n\nUser: $fallbackText" else fallbackText
    } else {
      fallbackText
    }

    if (openRouterMode && engineValue() != "opencode") {
      dispatchOpenRouterPrompt(fallbackText)
      return
    }

    val useLocalDebian = local.isChecked

    working = true
    syncTyping("thinking…")
    refreshUi()
    BackgroundRunner.ensureRunning(this)

    lifecycleScope.launch(Dispatchers.IO) {
      try {
        val files = buildPromptFiles(attachments, cwdValue, useLocalDebian)
        engine.prompt(outboundPrompt, files)
      } catch (e: Exception) {
        runOnUiThread {
          appendLine("[error] ${e.message}")
          finalizeActiveTurn()
          working = false
          syncTyping()
          refreshUi()
        }
      }
    }
  }

  private fun dispatchOpenRouterPrompt(prompt: String) {
    val key = authRepo.getOpenRouterApiKey()
    val model = openRouterModel
    if (key == null || model.isNullOrBlank()) {
      openRouterMode = false
      prefs.edit().putBoolean("openrouter_mode", false).apply()
      Toast.makeText(this, "OpenRouter key/model missing — falling back to the agent", Toast.LENGTH_LONG).show()
      return
    }

    // Capture both the source chat and its history before the request leaves
    // the UI thread. Never read/write whichever chat happens to be selected
    // when the network response eventually arrives.
    val sourceSessionId = currentSession.id
    val sourceWorkspace = currentSession.cwd
    val history = currentSession.items
      .filter { it.kind == ChatItemKind.USER || it.kind == ChatItemKind.AI }
      .takeLast(20)
      .map {
        OpenRouterMessage(
          if (it.kind == ChatItemKind.USER) "user" else "assistant",
          it.text
        )
      }
      .toMutableList()
    if (history.isEmpty() || history.last().role != "user" || history.last().content != prompt) {
      history.add(OpenRouterMessage("user", prompt))
    }

    working = true
    syncTyping("OpenRouter thinking…")
    refreshUi()
    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        runCatching { openRouterApi.chat(key, model, history) }
      }
      val isSourceActive = currentSession.id == sourceSessionId
      val destination = if (isSourceActive) {
        currentSession
      } else {
        AcpSessionStore.load(this@AcpActivity, sourceSessionId)
      }
      if (destination != null && sameWorkspace(destination.cwd, sourceWorkspace)) {
        result.fold(
          onSuccess = { answer ->
            val item = ChatItem(kind = ChatItemKind.AI, text = answer, model = "OpenRouter · $model")
            destination.items.add(item)
            AcpSessionStore.save(this@AcpActivity, destination)
            if (isSourceActive) addCompletedAiBubbleView(item)
          },
          onFailure = { err ->
            val item = ChatItem(kind = ChatItemKind.AI, text = "[OpenRouter error] ${err.message}", model = "OpenRouter")
            destination.items.add(item)
            AcpSessionStore.save(this@AcpActivity, destination)
            if (isSourceActive) {
              addCompletedAiBubbleView(item)
              appendLine("[openrouter error] ${err.message}")
            }
          }
        )
      }

      // A stale request may finish after the user has switched chats. It may
      // update only its originating transcript, never the newly active chat.
      if (isSourceActive) {
        working = false
        finalizeActiveTurn()
        syncTyping()
        refreshUi()
        if (pinnedBottom) scrollToEnd(immediate = false)
      }
    }
  }

  private fun stopCurrentRun() {
    resolvePermission(cancelledOutcome())
    engine.cancel()
    working = false
    finalizeActiveTurn()
    appendLine("[cancelled]")
    val note = ChatItem(kind = ChatItemKind.SYSTEM, text = "Stopped")
    currentSession.items.add(note)
    addSystemNoteView(note)
    AcpSessionStore.save(this, currentSession)
    syncTyping()
    refreshUi()
  }

  override fun onPause() {
    if (::currentSession.isInitialized) {
      AcpSessionStore.save(this, currentSession)
    }
    super.onPause()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    if (::currentSession.isInitialized) {
      outState.putString("active_acp_session_id", currentSession.id)
    }
    super.onSaveInstanceState(outState)
  }

  override fun onResume() {
    super.onResume()
    refreshGitInfo()
    BackgroundRunner.ensureRunning(this)
  }

  override fun onDestroy() {
    typingAnims.forEach { it.cancel() }
    typingAnims.clear()
    resolvePermission(cancelledOutcome())
    engine.close()
    super.onDestroy()
  }

  // ------------------------------------------------------------------ Chat Bubble Renderers

  /**
   * User command box on the right in a yellow box.
   */
  private fun addUserBubbleView(item: ChatItem) {
    val view = layoutInflater.inflate(R.layout.item_chat_user, chatContainer, false)
    val tvText = view.findViewById<TextView>(R.id.tv_user_text)
    val tvTime = view.findViewById<TextView>(R.id.tv_user_time)
    val attachBox = view.findViewById<LinearLayout>(R.id.user_attach_box)

    tvText.text = item.text
    tvText.visibility = if (item.text.isBlank()) View.GONE else View.VISIBLE
    tvTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.timestamp))
    renderUserAttachments(attachBox, item.attachments)

    chatContainer.addView(view)
  }

  /**
   * Completed AI response box on the left in a blue box.
   */
  private fun addCompletedAiBubbleView(item: ChatItem) {
    val view = layoutInflater.inflate(R.layout.item_chat_ai, chatContainer, false)
    val tvText = view.findViewById<TextView>(R.id.tv_ai_text)
    val tvModel = view.findViewById<TextView>(R.id.tv_ai_model)
    val btnCopy = view.findViewById<TextView>(R.id.btn_ai_copy)

    if (!item.model.isNullOrBlank()) {
      tvModel.text = "· ${item.model}"
    }

    btnCopy.setOnClickListener {
      val cm = getSystemService(ClipboardManager::class.java)
      cm.setPrimaryClip(ClipData.newPlainText("AI response", item.text))
      Toast.makeText(this, "Copied response", Toast.LENGTH_SHORT).show()
    }

    try {
      tvText.text = Markdown.toSpan(item.text)
      tvText.movementMethod = LinkMovementMethod.getInstance()
    } catch (_: Exception) {
      tvText.text = item.text
    }
    chatContainer.addView(view)
  }

  private fun appendAiText(chunk: String) {
    if (chunk.isEmpty()) return
    // Once answer text begins, settle any open streaming thought preview
    finalizeThoughtBox()
    syncTyping("responding…")

    if (activeAiItem == null) {
      val activeModelId = engine.session?.currentModel ?: selectedModelId
      val modelName = modelChoices.firstOrNull { it.value == activeModelId }?.name
        ?: activeModelId
      val item = ChatItem(kind = ChatItemKind.AI, text = chunk, model = modelName)
      currentSession.items.add(item)

      val view = layoutInflater.inflate(R.layout.item_chat_ai, chatContainer, false)
      val tvText = view.findViewById<TextView>(R.id.tv_ai_text)
      val tvModel = view.findViewById<TextView>(R.id.tv_ai_model)
      val btnCopy = view.findViewById<TextView>(R.id.btn_ai_copy)

      if (!modelName.isNullOrBlank()) tvModel.text = "· $modelName"
      btnCopy.setOnClickListener {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("AI response", item.text))
        Toast.makeText(this, "Copied response", Toast.LENGTH_SHORT).show()
      }

      tvText.text = item.text
      chatContainer.addView(view)
      activeAiItem = item
      activeAiTextView = tvText
    } else {
      activeAiItem?.let {
        it.text += chunk
        activeAiTextView?.text = it.text
      }
    }

    syncEmptyHero()
    if (pinnedBottom) scrollToEnd(immediate = false)
  }

  private fun finalizeAiBubble() {
    val item = activeAiItem
    val tv = activeAiTextView
    if (item != null && tv != null && item.text.isNotEmpty()) {
      try {
        tv.text = Markdown.toSpan(item.text)
        tv.movementMethod = LinkMovementMethod.getInstance()
      } catch (_: Exception) {
        tv.text = item.text
      }
      if (isQuotaMessage(item.text)) {
        addQuotaHelpCard(item.model ?: engine.session?.currentModel ?: selectedModelId)
      }
    }
    activeAiItem = null
    activeAiTextView = null
  }

  // ------------------------------------------------------------------ Thinking Box (Click to Expand)

  private fun appendThoughtChunk(chunk: String) {
    if (chunk.isEmpty()) return
    syncTyping("thinking…")

    if (activeThoughtItem == null) {
      val item = ChatItem(
        kind = ChatItemKind.THOUGHT,
        text = chunk,
        expanded = prefs.getBoolean("expand_thinking", false)
      )
      currentSession.items.add(item)
      val view = addThoughtBoxView(item, streaming = true)
      activeThoughtItem = item
      activeThoughtView = view
    } else {
      activeThoughtItem?.let { item ->
        item.text += chunk
        activeThoughtView?.let { v -> bindThoughtBoxState(v, item, streaming = true) }
      }
    }

    syncEmptyHero()
    if (pinnedBottom) scrollToEnd(immediate = false)
  }

  private fun addThoughtBoxView(item: ChatItem, streaming: Boolean): View {
    val view = layoutInflater.inflate(R.layout.item_chat_thought, chatContainer, false)
    val card = view.findViewById<LinearLayout>(R.id.thought_card)
    bindThoughtBoxState(view, item, streaming)

    card.setOnClickListener {
      AppSheet.haptic(it)
      item.expanded = !item.expanded
      val stillStreaming = (item == activeThoughtItem) && working
      bindThoughtBoxState(view, item, streaming = stillStreaming)
      AcpSessionStore.save(this, currentSession)
    }

    chatContainer.addView(view)
    return view
  }

  private fun bindThoughtBoxState(view: View, item: ChatItem, streaming: Boolean) {
    val tvLabel = view.findViewById<TextView>(R.id.tv_thought_label)
    val tvChevron = view.findViewById<TextView>(R.id.tv_thought_chevron)
    val tvPreview = view.findViewById<TextView>(R.id.tv_thought_preview)
    val tvBody = view.findViewById<TextView>(R.id.tv_thought_body)

    tvLabel.text = if (streaming) "THINKING…" else "THINKING"
    tvChevron.text = if (item.expanded) "▾" else "▸"

    if (item.expanded) {
      tvPreview.visibility = View.GONE
      tvBody.visibility = View.VISIBLE
      val bodyText = item.text.trim().ifEmpty { "…" }
      tvBody.text = if (streaming) "$bodyText▍" else bodyText
    } else {
      tvBody.visibility = View.GONE
      if (streaming) {
        tvPreview.visibility = View.VISIBLE
        val win = item.text.trim().takeLast(240)
        tvPreview.text = if (win.isEmpty()) "…" else "$win▍"
      } else {
        tvPreview.visibility = View.GONE
      }
    }
  }

  private fun finalizeThoughtBox() {
    val item = activeThoughtItem
    val view = activeThoughtView
    if (item != null && view != null) {
      bindThoughtBoxState(view, item, streaming = false)
    }
    activeThoughtItem = null
    activeThoughtView = null
  }

  private fun finalizeActiveTurn() {
    finalizeThoughtBox()
    finalizeAiBubble()
    AcpSessionStore.save(this, currentSession)
  }

  // ------------------------------------------------------------------ Expandable Tool & Plan Cards

  private fun addToolCardView(item: ChatItem): View {
    val view = layoutInflater.inflate(R.layout.item_chat_tool, chatContainer, false)
    bindToolCard(view, item)
    view.findViewById<LinearLayout>(R.id.tool_bubble_box).setOnClickListener {
      if (item.toolInput.isNullOrBlank() && item.toolOutput.isNullOrBlank() && item.detail.isNullOrBlank()) {
        return@setOnClickListener
      }
      AppSheet.haptic(it)
      item.expanded = !item.expanded
      bindToolCard(view, item)
      AcpSessionStore.save(this, currentSession)
    }
    chatContainer.addView(view)
    return view
  }

  private fun bindToolCard(view: View, item: ChatItem) {
    val disc = view.findViewById<TextView>(R.id.tv_tool_disc)
    val tvTitle = view.findViewById<TextView>(R.id.tv_tool_title)
    val tvSub = view.findViewById<TextView>(R.id.tv_tool_subtitle)
    val chev = view.findViewById<TextView>(R.id.tv_tool_chevron)
    val inputSection = view.findViewById<View>(R.id.tool_input_section)
    val tvInput = view.findViewById<TextView>(R.id.tv_tool_input)
    val outputSection = view.findViewById<View>(R.id.tool_output_section)
    val tvOutputLabel = view.findViewById<TextView>(R.id.tv_tool_output_label)
    val tvOutput = view.findViewById<TextView>(R.id.tv_tool_output)

    val kind = item.toolKind.orEmpty().lowercase(Locale.ROOT)
    val titleLower = item.title.orEmpty().lowercase(Locale.ROOT)
    disc.text = when {
      titleLower.contains("git") -> "⎇"
      kind.contains("bash") || kind.contains("terminal") || kind.contains("exec") -> "$"
      kind.contains("edit") || kind.contains("write") -> "✎"
      kind.contains("read") || kind.contains("search") || kind.contains("grep") -> "⌕"
      else -> "⚙"
    }

    tvTitle.text = item.title?.ifBlank { kind.ifBlank { "Tool" } } ?: "Tool"
    val st = item.status?.lowercase(Locale.ROOT).orEmpty()
    val statusWord = when {
      st == "error" || st == "failed" -> "error"
      st == "completed" || st == "done" -> "done"
      st.isNotBlank() -> "$st…"
      else -> "done"
    }
    tvSub.text = if (kind.isNotBlank()) "$kind · $statusWord" else statusWord

    val input = item.toolInput?.trimEnd()?.takeIf { it.isNotBlank() }
    val output = (item.toolOutput ?: item.detail)?.trimEnd()?.takeIf { it.isNotBlank() }
    val hasBody = input != null || output != null
    if (hasBody) {
      chev.visibility = View.VISIBLE
      chev.text = if (item.expanded) "▾" else "▸"
    } else {
      chev.visibility = View.GONE
    }

    if (hasBody && item.expanded && input != null) {
      inputSection.visibility = View.VISIBLE
      tvInput.text = input
    } else {
      inputSection.visibility = View.GONE
    }
    if (hasBody && item.expanded && output != null) {
      outputSection.visibility = View.VISIBLE
      tvOutputLabel.text = if (kind == "plan") "PLAN" else "OUTPUT"
      tvOutput.text = output
    } else {
      outputSection.visibility = View.GONE
    }
  }

  private fun addPlanCardView(item: ChatItem) {
    val view = addToolCardView(item)
    view.findViewById<TextView>(R.id.tv_tool_disc).text = "☰"
  }

  private fun mergeToolOutput(current: String?, incoming: String?): String? {
    if (incoming.isNullOrBlank()) return current
    if (current.isNullOrBlank()) return incoming
    if (incoming == current) return current
    if (incoming.startsWith(current)) return incoming
    if (current.startsWith(incoming)) return current
    return incoming
  }

  private fun addSystemNoteView(item: ChatItem) {
    val tv = TextView(this).apply {
      text = item.text
      textSize = 11f
      gravity = Gravity.CENTER
      setTextColor(getColor(R.color.text_tertiary))
      setPadding(0, AppSheet.dp(this@AcpActivity, 6), 0, AppSheet.dp(this@AcpActivity, 6))
    }
    chatContainer.addView(tv)
  }

  // ------------------------------------------------------------------ Sessions & Command Palette Sheets

  private fun showSessionsSheet() {
    val sheet = AppSheet.show(this, "Sessions", "Switch, resume, or start a fresh chat") ?: return

    sheet.row("＋", "New chat", "start fresh — previous chats stay saved", getColor(R.color.primary)) {
      sheet.dismiss()
      startNewChat()
    }

    val currentCwd = AcpSessionStore.workspaceKey(cwd.text.toString())
    // The session picker is scoped to the active workspace. To open another
    // project's chats, open that project from the home screen first.
    val sorted = AcpSessionStore.list(this, currentCwd).sortedByDescending { it.updatedAt }

    if (sorted.isEmpty()) {
      sheet.msg("No saved chats for this workspace yet.")
    } else {
      for (s in sorted) {
        val isCurrent = s.id == currentSession.id
        val isBusy = isCurrent && working
        val folderName = File(s.cwd).name.ifBlank { s.cwd }
        val timeAgo = AcpSessionStore.relativeTime(s.updatedAt)
        val sub = buildString {
          if (isBusy) append("RUNNING NOW · ")
          append(timeAgo)
          append(" · ${s.items.size} msgs")
          if (s.cwd != currentCwd) append(" · $folderName")
        }
        val rowColor = if (isBusy) getColor(R.color.git_clean_green) else getColor(R.color.primary)

        val rowView = LinearLayout(this).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          val p = AppSheet.dp(this@AcpActivity, 12)
          setPadding(p, AppSheet.dp(this@AcpActivity, 10), p, AppSheet.dp(this@AcpActivity, 10))
          background = GradientDrawable().apply {
            setColor(if (isCurrent) getColor(R.color.primary_container) else getColor(R.color.surface))
            cornerRadius = AppSheet.dp(this@AcpActivity, 14).toFloat()
            setStroke(AppSheet.dp(this@AcpActivity, 1), if (isCurrent) rowColor else getColor(R.color.card_stroke))
          }
          isClickable = true
          isFocusable = true
          setOnClickListener {
            AppSheet.haptic(it)
            sheet.dismiss()
            if (!isCurrent) switchToStoredSession(s)
          }
          setOnLongClickListener {
            AppSheet.haptic(it)
            showSessionActionsSheet(sheet, s)
            true
          }
        }
        AppSheet.attachPress(rowView)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tvT = TextView(this).apply {
          text = (if (isCurrent) "● " else "") + s.title
          textSize = 14f
          setTypeface(typeface, Typeface.BOLD)
          setTextColor(getColor(R.color.on_background))
          maxLines = 1
        }
        val tvS = TextView(this).apply {
          text = sub
          textSize = 11f
          setTextColor(if (isBusy) getColor(R.color.git_clean_green) else getColor(R.color.text_secondary))
          maxLines = 1
        }
        col.addView(tvT)
        col.addView(tvS)
        rowView.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val more = TextView(this).apply {
          text = "⋯"
          textSize = 16f
          setTextColor(getColor(R.color.text_secondary))
          setPadding(AppSheet.dp(this@AcpActivity, 10), AppSheet.dp(this@AcpActivity, 4), AppSheet.dp(this@AcpActivity, 6), AppSheet.dp(this@AcpActivity, 4))
          setOnClickListener {
            AppSheet.haptic(it)
            showSessionActionsSheet(sheet, s)
          }
        }
        rowView.addView(more)

        sheet.addView(rowView.apply {
          layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
          ).apply { bottomMargin = AppSheet.dp(this@AcpActivity, 8) }
        })
      }
    }

    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showSessionActionsSheet(parentSheet: AppSheet, s: StoredAcpSession) {
    val acts = AppSheet.show(this, s.title, "Session actions") ?: return
    acts.row("▸", "Open", "load this conversation", getColor(R.color.primary)) {
      acts.dismiss()
      parentSheet.dismiss()
      switchToStoredSession(s)
    }
    acts.row("✎", "Rename", "give this chat a custom name", getColor(R.color.primary)) {
      acts.dismiss()
      val renameSheet = AppSheet.show(this, "Rename chat") ?: return@row
      val et = renameSheet.input("Chat title", s.title)
      renameSheet.pill("Save", AppSheet.PRIMARY, autoDismiss = false) {
        val newTitle = et.text.toString().trim()
        if (newTitle.isNotEmpty()) {
          AcpSessionStore.rename(this, s.id, newTitle)
          if (s.id == currentSession.id) {
            currentSession.title = newTitle
            tvHeaderTitle.text = newTitle
          }
          renameSheet.dismiss()
          parentSheet.dismiss()
          showSessionsSheet()
        }
      }
      renameSheet.pill("Cancel", AppSheet.QUIET)
    }
    acts.row("✕", "Delete", "removes this chat transcript", getColor(R.color.error)) {
      acts.dismiss()
      val confirm = AppSheet.show(this, "Delete session?", s.title) ?: return@row
      confirm.pill("Delete", AppSheet.DANGER) {
        AcpSessionStore.delete(this, s.id)
        if (s.id == currentSession.id) {
          startNewChat()
        }
        parentSheet.dismiss()
      }
      confirm.pill("Cancel", AppSheet.QUIET)
    }
    acts.pill("Cancel", AppSheet.QUIET)
  }

  private fun startNewChat(afterReady: (() -> Unit)? = null) {
    if (connecting || switchingSession) {
      Toast.makeText(this, "Wait for the current connection or chat switch to finish.", Toast.LENGTH_LONG).show()
      return
    }
    if (working) stopCurrentRun()
    AcpSessionStore.save(this, currentSession)

    val activeCwd = AcpSessionStore.workspaceKey(cwd.text.toString())
    cwd.setText(activeCwd)
    if (connected) switchingSession = true
    currentSession = StoredAcpSession(
      cwd = activeCwd,
      model = selectedModelId,
      mode = selectedModeId,
      effort = selectedEffortId,
      engine = engineValue()
    )
    needsContextSeed = false
    usedTokens = null
    contextSize = null
    sessionCost = null
    renderStoredSession()
    AcpSessionStore.save(this, currentSession)

    if (connected) {
      val localSessionId = currentSession.id
      val preferredOptions = currentSession.extraOptions.toMap()
      lifecycleScope.launch {
        runCatching {
          engine.switchSession(
            cwd = activeCwd,
            resumeSessionId = null,
            preferredModel = selectedModelId,
            preferredMode = selectedModeId,
            preferredEffort = selectedEffortId,
            preferredOptions = preferredOptions,
            suppressReplayOnLoad = false
          )
        }.onSuccess { session ->
          if (currentSession.id != localSessionId || !sameWorkspace(currentSession.cwd, activeCwd)) return@onSuccess
          switchingSession = false
          currentSession.acpSessionId = session.id
          currentSession.engine = engineValue()
          AcpSessionStore.save(this@AcpActivity, currentSession)
          refreshUi()
          afterReady?.invoke()
        }.onFailure { error ->
          if (currentSession.id != localSessionId) return@onFailure
          switchingSession = false
          connected = false
          appendLine("[error] Could not start a separate chat: ${error.message}")
          connectionPanel.visibility = View.VISIBLE
          refreshUi()
        }
      }
    } else {
      switchingSession = false
      afterReady?.invoke()
    }
  }

  private fun switchToStoredSession(target: StoredAcpSession) {
    if (connecting || switchingSession) {
      Toast.makeText(this, "Wait for the current connection or chat switch to finish.", Toast.LENGTH_LONG).show()
      return
    }
    val activeCwd = AcpSessionStore.workspaceKey(cwd.text.toString())
    if (!sameWorkspace(target.cwd, activeCwd)) {
      Toast.makeText(this, "That chat belongs to another workspace. Open its project first.", Toast.LENGTH_LONG).show()
      return
    }
    if (working) stopCurrentRun()
    AcpSessionStore.save(this, currentSession)

    val reloaded = AcpSessionStore.load(this, target.id) ?: target
    if (connected) switchingSession = true
    currentSession = reloaded
    selectedModelId = reloaded.model ?: selectedModelId
    selectedModeId = reloaded.mode ?: selectedModeId
    selectedEffortId = reloaded.effort ?: selectedEffortId
    usedTokens = reloaded.usedTokens
    contextSize = reloaded.contextSize
    sessionCost = null
    needsContextSeed = reloaded.items.isNotEmpty()

    if (reloaded.cwd.isNotBlank() && reloaded.cwd != cwd.text.toString().trim()) {
      cwd.setText(reloaded.cwd)
      refreshGitInfo()
    }
    renderStoredSession()

    if (connected) {
      val localSessionId = reloaded.id
      val resumeForTarget = reloaded.acpSessionId?.takeIf { reloaded.engine == engineValue() }
      lifecycleScope.launch {
        runCatching {
          engine.switchSession(
            cwd = activeCwd,
            resumeSessionId = resumeForTarget,
            preferredModel = reloaded.model ?: selectedModelId,
            preferredMode = reloaded.mode ?: selectedModeId,
            preferredEffort = reloaded.effort ?: selectedEffortId,
            preferredOptions = reloaded.extraOptions,
            suppressReplayOnLoad = resumeForTarget != null && reloaded.items.isNotEmpty()
          )
        }.onSuccess { session ->
          if (currentSession.id != localSessionId || !sameWorkspace(currentSession.cwd, activeCwd)) return@onSuccess
          switchingSession = false
          if (session.id == resumeForTarget) {
            needsContextSeed = false
          }
          currentSession.acpSessionId = session.id
          currentSession.engine = engineValue()
          AcpSessionStore.save(this@AcpActivity, currentSession)
          refreshUi()
        }.onFailure { error ->
          if (currentSession.id != localSessionId) return@onFailure
          switchingSession = false
          connected = false
          appendLine("[error] Could not restore this chat: ${error.message}")
          connectionPanel.visibility = View.VISIBLE
          refreshUi()
        }
      }
    } else {
      switchingSession = false
    }
  }

  private fun showCommandPalette() {
    val sheet = AppSheet.show(this, "Command palette", "Quick actions & workspace controls") ?: return

    sheet.row("＋", "New chat", "start a fresh conversation", getColor(R.color.primary)) {
      sheet.dismiss()
      startNewChat()
    }
    sheet.row("≡", "Sessions", "browse or resume saved chats", getColor(R.color.primary)) {
      sheet.dismiss()
      showSessionsSheet()
    }
    sheet.row("/", "Slash commands", "insert or run CLI commands (/plan, /compact, /btw…)", getColor(R.color.primary)) {
      sheet.dismiss()
      showSlashCommandsSheet()
    }
    sheet.row("⎇", "Git & GitHub Tools", "diff, commits, branches, Actions CI, terminal", getColor(R.color.primary)) {
      sheet.dismiss()
      showGitToolsDialog("status")
    }
    sheet.row("◈", "Model", "current: ${chipModel.text}", getColor(R.color.primary)) {
      sheet.dismiss()
      showModelSheet()
    }
    sheet.row("🧠", "Thinking effort", "current: ${effortLabel() ?: "auto / model default"}", getColor(R.color.primary)) {
      sheet.dismiss()
      showEffortSheet()
    }
    sheet.row("⚡", "Mode", "current: ${chipMode.text}", getColor(R.color.git_clean_green)) {
      sheet.dismiss()
      showModeSheet()
    }
    val turbo = prefs.getBoolean("turbo_mode", false)
    sheet.row(
      "🚀",
      "Turbo mode",
      if (turbo) "on — execute commands without approval" else "off — approve each command",
      getColor(R.color.git_clean_green),
      active = turbo
    ) {
      sheet.dismiss()
      val next = !turbo
      prefs.edit().putBoolean("turbo_mode", next).apply()
      refreshStatus()
      Toast.makeText(
        this,
        if (next) "Turbo mode on — commands will run automatically"
        else "Turbo mode off — commands need approval",
        Toast.LENGTH_LONG
      ).show()
    }
    if (extraOptions.isNotEmpty()) {
      sheet.row("⚙", "Agent session options", "${extraOptions.size} additional ACP option(s)", getColor(R.color.primary)) {
        sheet.dismiss()
        showExtraOptionsSheet()
      }
    }
    val expandThinking = prefs.getBoolean("expand_thinking", false)
    sheet.row("💭", "Expand thinking by default", if (expandThinking) "on — tap to collapse new thinking" else "off — tap to expand new thinking", getColor(R.color.text_secondary), active = expandThinking) {
      sheet.dismiss()
      val next = !expandThinking
      prefs.edit().putBoolean("expand_thinking", next).apply()
      Toast.makeText(this, if (next) "New thinking blocks will start expanded" else "New thinking blocks will start collapsed", Toast.LENGTH_SHORT).show()
    }
    if (local.isChecked) {
      val ver = Debian.agyVersion(this) ?: "installed"
      sheet.row("↻", "Update agent engine (agy)", "current: $ver — fetch latest ACP CLI", getColor(R.color.primary)) {
        sheet.dismiss()
        updateAgyEngine()
      }
    }
    sheet.row("⚙", "Connection settings", if (connectionPanel.visibility == View.VISIBLE) "hide panel" else "show host, API key & workspace", getColor(R.color.primary)) {
      sheet.dismiss()
      connectionPanel.visibility = if (connectionPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
      refreshUi()
    }
    sheet.row("📜", "Activity log", "view connection & protocol diagnostics", getColor(R.color.text_secondary)) {
      sheet.dismiss()
      showActivityLogSheet()
    }
    sheet.row("🗑", "Clear chat display", "wipe messages in this chat", getColor(R.color.error)) {
      sheet.dismiss()
      currentSession.items.clear()
      currentSession.title = "New chat"
      AcpSessionStore.save(this, currentSession)
      renderStoredSession()
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showModelSheet() {
    val isOpenCode = engineValue() == "opencode"
    val subtitle = if (isOpenCode) {
      "OpenCode provider models (agentic) — set the OpenRouter key in Connection settings"
    } else if (connected) {
      "Engine models + OpenRouter (incl. free)"
    } else {
      "Connect for engine models; OpenRouter models are available offline"
    }
    val sheet = AppSheet.show(this, "Model", subtitle) ?: return
    val choices = buildModelChoices()
    val openRouterIds = if (isOpenCode) emptySet() else openRouterFallbackChoices().map { it.value }.toSet()
    if (choices.isEmpty()) {
      sheet.msg("No model options reported yet. Connect to the ACP engine first.")
    } else {
      for (choice in choices) {
        val active = if (choice.value in openRouterIds) {
          openRouterMode && choice.value == openRouterModel
        } else {
          !openRouterMode && choice.value == selectedModelId
        }
        sheet.row("◈", choice.name, choice.value, getColor(R.color.primary), active = active) {
          sheet.dismiss()
          if (choice.value in openRouterIds) selectOpenRouterModel(choice)
          else switchModelConfirmed(choice)
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun buildModelChoices(): List<AcpChoice> {
    if (engineValue() == "opencode") {
      val base = modelChoices.toMutableList()
      val known = base.map { it.value }.toSet()
      base.addAll(openCodeCatalogChoices.filterNot { it.value in known })
      return base
    }
    val base = modelChoices.toMutableList()
    val openRouter = openRouterFallbackChoices()
    val known = base.map { it.value }.toSet()
    base.addAll(openRouter.filterNot { it.value in known })
    return base
  }

  private fun showEffortSheet() {
    val optName = engine.session?.effortOption?.name ?: "Thinking effort"
    val sub = when {
      !connected -> "Connect to load thinking levels for the active model"
      effortChoices.isEmpty() -> "Thinking effort is fixed or not exposed for the active model"
      else -> "Balance response speed vs reasoning depth"
    }
    val sheet = AppSheet.show(this, optName, sub) ?: return
    if (effortChoices.isEmpty()) {
      sheet.msg(
        if (!connected) "Connect to the ACP engine first to view available thinking levels (Low, Medium, High, Extra, Max)."
        else "The active model (${chipModel.text.toString().removeSuffix(" ▾")}) does not expose a separate thinking effort option in this session."
      )
    } else {
      for (choice in effortChoices) {
        val active = choice.value == selectedEffortId
        sheet.row("🧠", choice.name, choice.value, getColor(R.color.primary), active = active) {
          sheet.dismiss()
          switchEffortConfirmed(choice)
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showExtraOptionsSheet() {
    val sheet = AppSheet.show(this, "Agent options", "Additional session controls reported by ACP") ?: return
    if (extraOptions.isEmpty()) {
      sheet.msg("No additional session options reported.")
    } else {
      for (opt in extraOptions) {
        val currentName = opt.choices.firstOrNull { it.value == opt.current }?.name
          ?: opt.current.ifBlank { "default" }
        val desc = listOfNotNull("current: $currentName", opt.description).joinToString(" · ")
        sheet.row("⚙", opt.name, desc, getColor(R.color.primary)) {
          sheet.dismiss()
          showOptionPickerSheet(opt)
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showOptionPickerSheet(opt: AcpOption) {
    val sheet = AppSheet.show(this, opt.name, opt.description ?: "Select value") ?: return
    if (opt.choices.isEmpty()) {
      sheet.msg("Current value: ${opt.current.ifBlank { "(unset)" }}")
    } else {
      for (choice in opt.choices) {
        val active = choice.value == opt.current
        sheet.row("◈", choice.name, choice.value, getColor(R.color.primary), active = active) {
          sheet.dismiss()
          applyExtraOption(opt, choice)
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showSlashCommandsSheet() {
    val sheet = AppSheet.show(this, "Slash commands", "Tap a command to insert or run it in chat") ?: return
    val commandsToShow = if (availableCommands.isNotEmpty()) {
      availableCommands
    } else {
      listOf(
        AcpCommand("plan", "Create a step-by-step plan before editing", "<task>"),
        AcpCommand("compact", "Summarize conversation history to free context", null),
        AcpCommand("btw", "Ask a quick side question without altering plan", "<question>"),
        AcpCommand("usage", "Check active model quota and usage", null),
        AcpCommand("diff", "Review uncommitted changes in the workspace", null),
        AcpCommand("review", "Review code changes for bugs and edge cases", null)
      )
    }
    for (cmd in commandsToShow) {
      val label = "/" + cmd.name.removePrefix("/")
      val hint = cmd.inputHint?.let { " $it" } ?: ""
      val subtitle = cmd.description.ifBlank { "Run $label$hint" }
      sheet.row("/", "$label$hint", subtitle, getColor(R.color.primary)) {
        sheet.dismiss()
        if (cmd.inputHint == null && connected && !working && input.text.isNullOrBlank()) {
          dispatchPrompt(label)
        } else {
          setPromptOrSend("$label ")
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showModeSheet() {
    val sheet = AppSheet.show(this, "Agent mode", "Controls edit and command approval behavior") ?: return
    if (modeChoices.isEmpty()) {
      sheet.msg("No mode options reported yet. Connect to the ACP engine first.")
    } else {
      for (choice in modeChoices) {
        val active = choice.value == selectedModeId
        sheet.row("⚡", choice.name, choice.value, getColor(R.color.git_clean_green), active = active) {
          sheet.dismiss()
          switchModeConfirmed(choice)
        }
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showContextSheet() {
    val used = usedTokens ?: 0L
    val total = contextSize ?: 0L
    val pct = if (total > 0) ((used * 100.0) / total) else 0.0
    val msg = buildString {
      append("Model: ${modelChoices.firstOrNull { it.value == selectedModelId }?.name ?: selectedModelId ?: "default"}\n")
      effortLabel()?.let { append("Thinking effort: $it\n") }
      append("Mode: ${modeChoices.firstOrNull { it.value == selectedModeId }?.name ?: selectedModeId ?: "accept-edits"}\n")
      append("Tokens used: ${formatCompact(used)}\n")
      if (total > 0) append("Context window: ${formatCompact(total)} (${String.format(Locale.US, "%.1f%%", pct)})\n")
      sessionCost?.takeIf { it.isNotBlank() }?.let { append("Session cost: $it\n") }
      append("Messages in session: ${currentSession.items.size}\n")
      append("Workspace: ${cwd.text}")
    }
    AppSheet.show(this, "Context & session", currentSession.title)
      ?.msg(msg)
      ?.pill("Close", AppSheet.QUIET)
  }

  private fun showActivityLogSheet() {
    val sheet = AppSheet.show(this, "Activity log", "ACP connection & tool diagnostics") ?: return
    val tv = TextView(this).apply {
      text = activityLog.toString().ifBlank { "No activity logged yet." }
      textSize = 11f
      typeface = Typeface.MONOSPACE
      setTextColor(getColor(R.color.on_background))
      setTextIsSelectable(true)
      setPadding(AppSheet.dp(this@AcpActivity, 10), AppSheet.dp(this@AcpActivity, 8), AppSheet.dp(this@AcpActivity, 10), AppSheet.dp(this@AcpActivity, 8))
      setBackgroundResource(R.drawable.bg_git_bar)
    }
    sheet.addView(tv)
    sheet.pill("Copy log", AppSheet.PRIMARY) {
      val cm = getSystemService(ClipboardManager::class.java)
      cm.setPrimaryClip(ClipData.newPlainText("ACP activity", activityLog.toString()))
      Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  // ------------------------------------------------------------------ Git & GitHub Features

  private fun setupGitRepoFeatures() {
    btnGitTools.setOnClickListener {
      AppSheet.haptic(it)
      showGitToolsDialog("status")
    }
    gitRepoBar.setOnClickListener {
      AppSheet.haptic(it)
      showGitToolsDialog("status")
    }

    findViewById<View>(R.id.chip_git_status)?.setOnClickListener { runDirectGitCommand("status --short") }
    findViewById<View>(R.id.chip_git_diff)?.setOnClickListener { showGitToolsDialog("status") }
    findViewById<View>(R.id.chip_git_log)?.setOnClickListener { showGitToolsDialog("log") }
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
    findViewById<View>(R.id.chip_actions_ci)?.setOnClickListener { showGitToolsDialog("actions") }
    findViewById<View>(R.id.chip_repo_tour)?.setOnClickListener {
      setPromptOrSend("Please provide an architectural overview of this repository: directory structure, key components, frameworks used, and how to build and test the project.")
    }
  }

  private fun setPromptOrSend(prompt: String) {
    input.setText(prompt)
    input.setSelection(prompt.length)
    input.requestFocus()
    if (connected && !working) {
      Toast.makeText(this, "Prompt ready — tap ↑ to send", Toast.LENGTH_SHORT).show()
    }
  }

  private fun refreshGitInfo() {
    val selectedCwd = cwd.text.toString().trim()
    val basic = GitRepoHelper.inspect(this, selectedCwd)
    currentGitInfo = basic

    if (!basic.isRepo) {
      tvRepoName.text = "📁 ${basic.repoName}"
      tvGitBranch.text = "no git repo"
      tvGitStatus.text = "● local"
      tvGitStatus.setTextColor(getColor(R.color.text_secondary))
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
      val output = res.second.ifBlank { "(clean / empty output)" }
      val toolItem = ChatItem(
        kind = ChatItemKind.TOOL,
        title = "git $gitArgs",
        toolKind = "git",
        status = if (res.first == 0) "completed" else "error",
        toolOutput = output,
        expanded = true
      )
      currentSession.items.add(toolItem)
      addToolCardView(toolItem)
      syncEmptyHero()
      AcpSessionStore.save(this@AcpActivity, currentSession)
      if (pinnedBottom) scrollToEnd(immediate = false)
      refreshGitInfo()
    }
  }

  private fun showGitToolsDialog(initialTab: String = "status") {
    val selectedCwd = cwd.text.toString().trim()
    val info = currentGitInfo ?: GitRepoHelper.inspect(this, selectedCwd)

    val view = layoutInflater.inflate(R.layout.dialog_git_tools, null)
    val tvDialogRepoName = view.findViewById<TextView>(R.id.dialog_repo_name)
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

    tvDialogRepoName.text = "📁 ${info.repoName} (⎇ ${info.branch ?: "main"})"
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
    val sheet = AppSheet.show(this, "Git & GitHub Tools", info.githubSlug ?: info.repoName) ?: return
    btnClose.visibility = View.GONE
    sheet.addView(view)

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
          sheet.dismiss()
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
        sheet.dismiss()
      } else {
        Toast.makeText(this, "No content to review", Toast.LENGTH_SHORT).show()
      }
    }

    btnCopy.setOnClickListener {
      val cm = getSystemService(ClipboardManager::class.java)
      cm.setPrimaryClip(ClipData.newPlainText("Git output", tvOutput.text))
      Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    when (initialTab) {
      "log" -> loadLog()
      "branches" -> loadBranches()
      "actions" -> loadActions()
      "terminal" -> loadTerminal()
      else -> loadStatusDiff()
    }

    sheet.pill("Close", AppSheet.QUIET)
  }

  // ------------------------------------------------------------------ ACP Connection & Events

  private fun connect(resumeId: String? = null) {
    val selectedCwd = cwd.text.toString().trim()
    if (selectedCwd == "/root/project" || selectedCwd.startsWith("/root/project/")) {
      local.isChecked = true
    }
    val engineName = engineValue()
    val needDebian = engineName != "opencode" && !Debian.probeOk(this)
    val needEngine = if (engineName == "opencode") !Debian.opencodeReady(this) else !Debian.agyReady(this)
    if (local.isChecked && (needDebian || needEngine)) {
      if (engineName == "opencode" && openRouterKey.text.toString().trim().isBlank()) {
        appendLine("[error] OpenCode is agentic via OpenRouter — add an OpenRouter API key below, then tap Connect.")
        status.text = "OpenRouter key required for OpenCode"
        connectionPanel.visibility = View.VISIBLE
        openRouterKey.requestFocus()
        return
      }
      connecting = true
      refreshStatus()
      btnConnect.isEnabled = false
      appendLine(
        if (engineName == "opencode") "Preparing the standalone OpenCode engine..."
        else "Preparing Debian 12, Git, and the official agent engine..."
      )
      lifecycleScope.launch {
        val ok = withContext(Dispatchers.IO) {
          if (engineName == "opencode") {
            val installed = Debian.opencodeReady(this@AcpActivity) ||
              Debian.ensureOpencode(this@AcpActivity) { msg -> runOnUiThread { appendLine(msg) } }
            if (installed) {
              Debian.writeOpencodeConfig(
                this@AcpActivity,
                openRouterKey.text.toString().trim(),
                opencodeDefaultModel()
              )
            }
            installed
          } else {
            var ready = Debian.probeOk(this@AcpActivity)
            if (!ready) {
              ready = Debian.install(this@AcpActivity) { msg -> runOnUiThread { appendLine(msg) } } &&
                Debian.probeOk(this@AcpActivity)
            }
            if (!ready) return@withContext false
            Debian.agyReady(this@AcpActivity) || runCatching {
              Debian.install(this@AcpActivity) { msg -> runOnUiThread { appendLine(msg) } } &&
                Debian.agyReady(this@AcpActivity)
            }.getOrDefault(false)
          }
        }
        btnConnect.isEnabled = true
        if (ok) {
          doConnect(resumeId)
        } else {
          connecting = false
          status.text = "Local agent setup failed"
          appendLine("[error] Debian or the ${engineLabel(engineName)} engine is not ready")
          showSetup("local Debian agent setup failed")
        }
      }
      return
    }
    doConnect(resumeId)
  }

  private fun doConnect(resumeId: String? = null) {
    val hostValue = host.text.toString().trim().ifBlank { "127.0.0.1" }
    val portValue = port.text.toString().trim().toIntOrNull() ?: 8765
    val rawCwd = cwd.text.toString().trim().ifBlank {
      if (local.isChecked) "/root/project" else "/data/data/com.termux/files/home"
    }
    var useLocalDebian = local.isChecked
    var cwdValue = rawCwd

    // Termux paths are unreachable from the sandbox and always break the
    // relay's shell; remap them and force the app-managed Debian runtime.
    if (ProjectsStore.isTermuxPath(cwdValue)) {
      useLocalDebian = true
      cwdValue = ProjectsStore.remapLegacyPath(cwdValue)
    }
    if (useLocalDebian) {
      if (!(cwdValue == "/root/project" || cwdValue.startsWith("/root/project/"))) {
        cwdValue = "/root/project"
      }
    } else if (cwdValue == "/root" || cwdValue.startsWith("/root/project")) {
      cwdValue = "/data/data/com.termux/files/home"
    }
    if (useLocalDebian != local.isChecked) local.isChecked = useLocalDebian
    if (cwdValue != rawCwd || cwd.text.toString().trim() != cwdValue) {
      cwd.setText(cwdValue)
      prefs.edit().putString("cwd", cwdValue).apply()
    }
    if (useLocalDebian && (cwdValue == "/root/project" || cwdValue.startsWith("/root/project/"))) {
      val projectsRoot = File(filesDir, "projects").canonicalFile
      val relative = cwdValue.removePrefix("/root/project").trimStart('/')
      val workspace = File(projectsRoot, relative).canonicalFile
      if (workspace != projectsRoot && !workspace.path.startsWith(projectsRoot.path + File.separator)) {
        appendLine("[error] Workspace path must stay inside /root/project")
        status.text = "Invalid workspace path"
        connecting = false
        refreshUi()
        return
      }
      if (!workspace.exists() && !workspace.mkdirs()) {
        appendLine("[error] Cannot create local workspace: $cwdValue")
        status.text = "Workspace unavailable"
        connecting = false
        refreshUi()
        return
      }
      if (!workspace.isDirectory) {
        appendLine("[error] Workspace is not a directory: $cwdValue")
        status.text = "Workspace unavailable"
        connecting = false
        refreshUi()
        return
      }
    }
    val keyValue = apiKey.text.toString().trim().ifBlank { null }
    val openRouterValue = openRouterKey.text.toString().trim()
    val engineName = engineValue()
    if (engineName == "opencode" && openRouterValue.isBlank()) {
      appendLine("[error] OpenCode is agentic via OpenRouter — add an OpenRouter API key below.")
      status.text = "OpenRouter key required for OpenCode"
      connecting = false
      connectionPanel.visibility = View.VISIBLE
      openRouterKey.requestFocus()
      refreshUi()
      return
    }
    if (engineName == "opencode") {
      openRouterMode = false
      prefs.edit().putBoolean("openrouter_mode", false).apply()
      if (useLocalDebian) {
        Debian.writeOpencodeConfig(this, openRouterValue, opencodeDefaultModel())
      }
    }

    val workspaceChanged = resetSessionForWorkspace(cwdValue)

    prefs.edit()
      .putString("host", hostValue)
      .putString("port", portValue.toString())
      .putString("api_key", keyValue ?: "")
      .putString("cwd", cwdValue)
      .apply()
    if (keyValue != null) authRepo.setApiKey(keyValue)
    authRepo.setOpenRouterApiKey(openRouterValue)

    val engineChanged = prefs.getString("acp_session_engine", null) != engineName
    val sessionIdentityMatches = !workspaceChanged &&
      sameWorkspace(currentSession.cwd, cwdValue) &&
      currentSession.engine == engineName &&
      !resumeId.isNullOrBlank() &&
      resumeId == currentSession.acpSessionId
    val effectiveResume = if (engineChanged || !sessionIdentityMatches) null else resumeId
    val modelForEngine = if (engineName == "opencode") {
      selectedModelId?.takeIf { it.startsWith("openrouter/") }
    } else {
      selectedModelId
    }

    connecting = true
    status.text = when {
      local.isChecked && engineName == "opencode" -> "Connecting to OpenCode…"
      local.isChecked -> "Connecting to Debian agent…"
      else -> "Connecting to $hostValue:$portValue…"
    }
    btnConnect.isEnabled = false
    appendLine(
      when {
        local.isChecked && engineName == "opencode" -> "Connecting to standalone OpenCode agent ($cwdValue)"
        local.isChecked -> "Connecting to local Debian agent ($cwdValue)"
        else -> "Connecting to $hostValue:$portValue ($cwdValue)"
      }
    )

    val connectingConversationId = currentSession.id
    val connectingWorkspace = AcpSessionStore.workspaceKey(cwdValue)
    val connectionOptions = currentSession.extraOptions.toMap()
    val connectionHasTranscript = currentSession.items.isNotEmpty()
    lifecycleScope.launch {
      try {
        val session = engine.connect(
          this@AcpActivity,
          AcpConfig(
            host = hostValue,
            port = portValue,
            apiKey = keyValue,
            openRouterApiKey = openRouterValue.ifBlank { null },
            cwd = cwdValue,
            model = modelForEngine,
            mode = selectedModeId?.takeUnless { it == "auto" } ?: "accept-edits",
            effort = selectedEffortId,
            extraOptions = connectionOptions,
            localDebian = useLocalDebian,
            engine = engineName,
            resumeSessionId = effectiveResume,
            suppressReplayOnLoad = effectiveResume != null && connectionHasTranscript
          ),
          lifecycleScope,
          { event ->
            runOnUiThread {
              if (!switchingSession || event is AcpEvent.Ready) render(event)
            }
          },
          { params -> askPermission(params) }
        )
        // A user may switch chats while the transport is connecting. Do not
        // attach the new remote session to a different local conversation.
        if (currentSession.id != connectingConversationId ||
          !sameWorkspace(currentSession.cwd, connectingWorkspace) ||
          !sameWorkspace(cwd.text.toString(), connectingWorkspace)
        ) {
          engine.close()
          connected = false
          connecting = false
          connectionPanel.visibility = View.VISIBLE
          appendLine("[guard] Chat changed during connection. Reconnect to bind the agent to the selected chat.")
          refreshUi()
          return@launch
        }
        connected = true
        connecting = false
        connectionPanel.visibility = View.GONE
        BackgroundRunner.ensureRunning(this@AcpActivity)
        if (session.id == effectiveResume) {
          needsContextSeed = false
        }
        currentSession.acpSessionId = session.id
        currentSession.engine = engineName
        prefs.edit().putString("acp_session_engine", engineName).apply()
        populateOptions(session)
        if (engineName == "opencode" && openRouterValue.isNotBlank()) {
          openCodeCatalogChoices = runCatching {
            withContext(Dispatchers.IO) {
              openRouterApi.models(openRouterValue).map { model ->
                AcpChoice("openrouter/" + model.id, model.name)
              }
            }
          }.getOrDefault(emptyList())
        }
        AcpSessionStore.save(this@AcpActivity, currentSession)
        appendLine("Connected. Session ${session.id}")
        refreshGitInfo()
        refreshUi()
      } catch (e: Exception) {
        connected = false
        connecting = false
        connectionPanel.visibility = View.VISIBLE
        status.text = "Connection failed"
        appendLine("[error] ${e.message}")
        if (!useLocalDebian) {
          appendLine("Check that the Termux relay is still running: AGY=\"\$(command -v agy)\"; socat TCP-LISTEN:8765,bind=127.0.0.1,reuseaddr,fork EXEC:\"\$AGY acp\"")
        }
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
    connecting = false
    switchingSession = false
    working = false
    finalizeActiveTurn()
    syncTyping()
    appendLine("[disconnected]")
    refreshUi()
  }

  private fun switchModelConfirmed(choice: AcpChoice) {
    if (engineValue() == "opencode" && local.isChecked && choice.value.startsWith("openrouter/")) {
      val key = authRepo.getOpenRouterApiKey().orEmpty()
      if (key.isBlank()) {
        Toast.makeText(this, "OpenRouter API key is missing", Toast.LENGTH_LONG).show()
        return
      }
      if (!Debian.writeOpencodeConfig(this, key, choice.value.removePrefix("openrouter/"))) {
        Toast.makeText(this, "Could not save the OpenCode model configuration", Toast.LENGTH_LONG).show()
        return
      }
      selectedModelId = choice.value
      currentSession.model = choice.value
      AcpSessionStore.save(this, currentSession)
      if (connected) disconnect()
      connect(resumeId = null)
      return
    }
    applySessionPreference(
      label = "Model",
      choice = choice,
      getLocal = { selectedModelId },
      setLocal = { id ->
        selectedModelId = id
        currentSession.model = id
      },
      getRemote = { engine.session?.currentModel },
      applyRemote = { engine.setModel(choice.value) }
    )
  }

  private fun switchModeConfirmed(choice: AcpChoice) {
    applySessionPreference(
      label = "Agent mode",
      choice = choice,
      getLocal = { selectedModeId },
      setLocal = { id ->
        selectedModeId = id
        currentSession.mode = id
      },
      getRemote = { engine.session?.currentMode },
      applyRemote = { engine.setMode(choice.value) }
    )
  }

  private fun switchEffortConfirmed(choice: AcpChoice) {
    applySessionPreference(
      label = "Thinking effort",
      choice = choice,
      getLocal = { selectedEffortId },
      setLocal = { id ->
        selectedEffortId = id
        currentSession.effort = id
      },
      getRemote = { engine.session?.effortOption?.current?.ifBlank { null } },
      applyRemote = { engine.setEffort(choice.value) }
    )
  }

  private fun applyExtraOption(opt: AcpOption, choice: AcpChoice) {
    val previous = opt.current
    opt.current = choice.value
    currentSession.extraOptions[opt.id] = choice.value
    AcpSessionStore.save(this, currentSession)
    refreshUi()
    if (!connected) return

    status.text = "Updating ${opt.name}…"
    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) { runCatching { engine.setOption(opt.id, choice.value) } }
      result.onSuccess {
        appendLine("${opt.name} set to ${choice.value}")
        refreshUi()
      }.onFailure { err ->
        opt.current = previous
        if (previous.isBlank()) currentSession.extraOptions.remove(opt.id)
        else currentSession.extraOptions[opt.id] = previous
        AcpSessionStore.save(this@AcpActivity, currentSession)
        appendLine("[error] ${opt.name} failed (${choice.value}): ${err.message}")
        refreshUi()
        Toast.makeText(this@AcpActivity, "${opt.name} failed: ${err.message}", Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun effortLabel(): String? {
    val id = selectedEffortId?.ifBlank { null } ?: return null
    return effortChoices.firstOrNull { it.value == id }?.name ?: id
  }

  private fun applySessionPreference(
    label: String,
    choice: AcpChoice,
    getLocal: () -> String?,
    setLocal: (String?) -> Unit,
    getRemote: () -> String?,
    applyRemote: suspend () -> Unit
  ) {
    val previousId = getLocal()
    setLocal(choice.value)
    AcpSessionStore.save(this, currentSession)
    refreshUi()
    if (!connected) return

    status.text = "Switching ${label.lowercase(Locale.ROOT)} to ${choice.name}…"
    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) { runCatching { applyRemote() } }
      result.onSuccess {
        val confirmed = getRemote() ?: choice.value
        setLocal(confirmed)
        AcpSessionStore.save(this@AcpActivity, currentSession)
        appendLine("$label switched to $confirmed")
        refreshUi()
      }.onFailure { err ->
        val fallback = getRemote() ?: previousId
        setLocal(fallback)
        AcpSessionStore.save(this@AcpActivity, currentSession)
        appendLine("[error] $label switch failed (${choice.value}): ${err.message}")
        refreshUi()
        Toast.makeText(this@AcpActivity, "$label switch failed: ${err.message}", Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun updateAgyEngine() {
    if (working) stopCurrentRun()
    val wasConnected = connected
    if (connected) disconnect()
    connecting = true
    status.text = "Updating agent engine (agy)…"
    appendLine("Checking for agent engine (agy) updates…")
    lifecycleScope.launch {
      val ok = withContext(Dispatchers.IO) {
        runCatching {
          Debian.installAgy(this@AcpActivity) { msg -> runOnUiThread { appendLine(msg) } }
        }.getOrElse { err ->
          runOnUiThread { appendLine("[error] agy update failed: ${err.message}") }
          false
        }
      }
      connecting = false
      refreshUi()
      Toast.makeText(
        this@AcpActivity,
        if (ok) "Agent engine ready (${Debian.agyVersion(this@AcpActivity) ?: "latest"})" else "Agent engine update failed",
        Toast.LENGTH_LONG
      ).show()
      if (ok && wasConnected) {
        connect(resumeId = currentSession.acpSessionId)
      }
    }
  }

  private fun isQuotaMessage(text: String): Boolean {
    val lower = text.lowercase(Locale.ROOT)
    return lower.contains("individual quota reached") ||
      lower.contains("quota reached") ||
      lower.contains("quota exceeded") ||
      lower.contains("rate limit")
  }

  private fun findPreferredGeminiModel(): AcpChoice? =
    modelChoices.firstOrNull { it.value.equals("gemini-4-hydrogen", ignoreCase = true) }
      ?: modelChoices.firstOrNull { it.name.contains("Gemini 4 Hydrogen", ignoreCase = true) }
      ?: modelChoices.firstOrNull { it.value.contains("hydrogen", ignoreCase = true) }
      ?: modelChoices.firstOrNull { it.value.contains("gemini", ignoreCase = true) || it.name.contains("gemini", ignoreCase = true) }

  private fun engineValue(): String = prefs.getString("engine", "agy") ?: "agy"

  private fun engineLabel(value: String = engineValue()): String =
    if (value == "opencode") "OpenCode" else "Antigravity (agy)"

  private fun updateEngineToggle() {
    if (::engineToggle.isInitialized) engineToggle.text = "Engine: ${engineLabel()}"
  }

  private fun opencodeDefaultModel(): String {
    val saved = prefs.getString("openrouter_model", null)?.takeIf { it.isNotBlank() }
      ?: "google/gemma-4-31b-it:free"
    return saved.removePrefix("openrouter/")
  }

  private fun toggleEngine() {
    val next = if (engineValue() == "opencode") "agy" else "opencode"
    prefs.edit()
      .putString("engine", next)
      .putBoolean("openrouter_mode", false)
      .apply()
    openRouterMode = false
    if (connected) disconnect()
    connected = false
    currentSession.acpSessionId = null
    modelChoices = emptyList()
    selectedModelId = null
    selectedModeId = null
    selectedEffortId = null
    updateEngineToggle()
    refreshUi()
    Toast.makeText(this, "Engine: ${engineLabel(next)} — tap Connect", Toast.LENGTH_LONG).show()
  }

  private fun selectOpenRouterModel(choice: AcpChoice) {
    val key = authRepo.getOpenRouterApiKey()
    if (key == null) {
      Toast.makeText(this, "Add an OpenRouter API key first (cloud screen or ⚙ connection panel)", Toast.LENGTH_LONG).show()
      connectionPanel.visibility = View.VISIBLE
      openRouterKey.requestFocus()
      return
    }
    openRouterMode = true
    openRouterModel = choice.value
    prefs.edit()
      .putBoolean("openrouter_mode", true)
      .putString("openrouter_model", choice.value)
      .apply()
    appendLine("[openrouter] model set to ${choice.value} — prompts will use the OpenRouter API directly")
    Toast.makeText(this, "OpenRouter mode: ${choice.name}", Toast.LENGTH_LONG).show()
    refreshUi()
  }

  private fun openRouterFallbackChoices(): List<AcpChoice> = listOf(
    AcpChoice("meta/muse-ember-1.1:free", "OpenRouter · Meta: Muse Ember 1.1 (free)"),
    AcpChoice("~recursive/flint-latest:free", "OpenRouter · Recursive: Flint Latest (free)"),
    AcpChoice("recursive/flint-v1.1:free", "OpenRouter · Recursive: Flint 1.1 (free)"),
    AcpChoice("scaledown/toolcall:free", "OpenRouter · ScaleDown: Toolcall (free)"),
    AcpChoice("liquid/lfm-3-1.7b:free", "OpenRouter · LiquidAI: LFM3-1.7B (free)"),
    AcpChoice("particle-ai/particle-1:free", "OpenRouter · Particle AI: Particle-1 (free)"),
    AcpChoice("nvidia/nemotron-3.5-super-vl:free", "OpenRouter · NVIDIA: Nemotron 3.5 Super VL (free)"),
    AcpChoice("nvidia/nemotron-3.5-lightning:free", "OpenRouter · NVIDIA: Nemotron 3.5 Lightning (free)"),
    AcpChoice("nvidia/nemotron-3-ultra-550b-a55b:free", "OpenRouter · NVIDIA: Nemotron 3 Ultra (free)"),
    AcpChoice("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", "OpenRouter · NVIDIA: Nemotron 3 Nano Omni (free)"),
    AcpChoice("google/gemma-4-26b-a4b-it:free", "OpenRouter · Google: Gemma 4 26B A4B  (free)"),
    AcpChoice("google/gemma-4-31b-it:free", "OpenRouter · Google: Gemma 4 31B (free)"),
    AcpChoice("google/gemini-4-hydrogen", "OpenRouter · Google: Gemini 4 Hydrogen"),
    AcpChoice("google/gemini-4-neon", "OpenRouter · Google: Gemini 4 Neon"),
    AcpChoice("google/gemini-4-carbon", "OpenRouter · Google: Gemini 4 Carbon"),
    AcpChoice("google/gemini-nano-banana-3", "OpenRouter · Google: Nano Banana 3"),
    AcpChoice("google/gemini-omni-1.2-flash", "OpenRouter · Google: Gemini Omni 1.2 Flash"),
    AcpChoice("deepseek/deepseek-v4.1-flash", "OpenRouter · DeepSeek: DeepSeek V4.1 Flash"),
    AcpChoice("deepseek/deepseek-v4-pro-0813", "OpenRouter · DeepSeek: DeepSeek V4 Pro 0813"),
    AcpChoice("~deepseek/deepseek-flash-latest", "OpenRouter · DeepSeek: DeepSeek Flash Latest"),
    AcpChoice("meta-llama/llama-4-maverick", "OpenRouter · Meta: Llama 4 Maverick"),
    AcpChoice("meta-llama/llama-4-scout", "OpenRouter · Meta: Llama 4 Scout"),
    AcpChoice("meta-llama/llama-3.3-70b-instruct", "OpenRouter · Meta: Llama 3.3 70B Instruct"),
    AcpChoice("qwen/qwen4-35b-a3b", "OpenRouter · Qwen: Qwen4 35B A3B"),
    AcpChoice("qwen/qwen4-max", "OpenRouter · Qwen: Qwen4 Max"),
    AcpChoice("qwen/qwen3.8-flash", "OpenRouter · Qwen: Qwen3.8 Flash"),
    AcpChoice("mistralai/mistral-small-2603", "OpenRouter · Mistral: Mistral Small 4"),
  )

  private fun addQuotaHelpCard(failedModel: String?) {
    val geminiChoice = findPreferredGeminiModel()
    val usedModel = failedModel.orEmpty()
    val isGeminiModel = usedModel.contains("gemini", ignoreCase = true)
    val openRouterKey = authRepo.getOpenRouterApiKey()
    val openRouterFallback = openRouterFallbackChoices().firstOrNull { it.value.contains("gemini", ignoreCase = true) }

    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundResource(R.drawable.bg_perm_card)
      val p = AppSheet.dp(this@AcpActivity, 14)
      setPadding(p, AppSheet.dp(this@AcpActivity, 12), p, AppSheet.dp(this@AcpActivity, 12))
    }

    val head = TextView(this).apply {
      text = "⚡ Quota troubleshooting"
      textSize = 12f
      setTypeface(typeface, Typeface.BOLD)
      setTextColor(getColor(R.color.primary))
    }
    card.addView(head)

    val detail = buildString {
      if (!isGeminiModel && geminiChoice != null) {
        append("The response came from ${usedModel.ifBlank { "a third-party model" }}, which uses a separate quota pool from Gemini models. ")
        append("Switch to ${geminiChoice.name} to use your Gemini quota.")
      } else {
        append("Antigravity separates Gemini and Claude/GPT quota pools. ")
        append("If your quota hasn't finished yet, try updating the `agy` engine, reconnecting to refresh session state, or refreshing sign-in (`agy acp --login`) / setting a Gemini API key in Connection settings.")
      }
      if (openRouterKey != null && openRouterFallback != null) {
        append(" An OpenRouter API key is saved — when the Google quota is exhausted, OpenRouter can finish the task on its own quota pool. Tap the fallback action below to continue.")
      }
    }

    val body = TextView(this).apply {
      text = detail
      textSize = 13f
      setTextColor(getColor(R.color.on_background))
      setPadding(0, AppSheet.dp(this@AcpActivity, 4), 0, AppSheet.dp(this@AcpActivity, 10))
    }
    card.addView(body)

    fun actionPill(label: String, primary: Boolean, onClick: () -> Unit) {
      val pill = TextView(this).apply {
        text = label
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = AppSheet.dp(this@AcpActivity, 36)
        setTextColor(if (primary) getColor(R.color.on_primary) else getColor(R.color.on_background))
        background = GradientDrawable().apply {
          setColor(if (primary) getColor(R.color.primary) else getColor(R.color.surface))
          cornerRadius = AppSheet.dp(this@AcpActivity, 18).toFloat()
        }
        setOnClickListener {
          AppSheet.haptic(it)
          onClick()
        }
      }
      AppSheet.attachPress(pill)
      card.addView(pill, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
      ).apply { topMargin = AppSheet.dp(this@AcpActivity, 6) })
    }

    if (geminiChoice != null &&
      !usedModel.equals(geminiChoice.value, ignoreCase = true) &&
      !usedModel.equals(geminiChoice.name, ignoreCase = true)
    ) {
      actionPill("Switch to ${geminiChoice.name}", primary = true) {
        switchModelConfirmed(geminiChoice)
      }
    }
    if (openRouterKey != null && openRouterFallback != null && engineValue() != "opencode") {
      actionPill("Continue with OpenRouter (${openRouterFallback.name})", primary = true) {
        selectOpenRouterModel(openRouterFallback)
        val last = currentSession.items.lastOrNull { it.kind == ChatItemKind.USER }?.text
        if (!last.isNullOrBlank()) dispatchOpenRouterPrompt(last)
      }
    }
    if (local.isChecked) {
      actionPill("Update agent engine (agy)", primary = false) {
        updateAgyEngine()
      }
    }
    actionPill("Reconnect & refresh session", primary = false) {
      if (connected) disconnect()
      connect(resumeId = currentSession.acpSessionId)
    }

    chatContainer.addView(card, LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
      topMargin = AppSheet.dp(this@AcpActivity, 4)
      bottomMargin = AppSheet.dp(this@AcpActivity, 8)
    })
    if (pinnedBottom) scrollToEnd(immediate = false)

    if (openRouterKey != null && !openRouterMode && !autoFallbackAttempted && !working && engineValue() != "opencode") {
      autoFallbackAttempted = true
      val freeChoices = openRouterFallbackChoices().filter { it.value.endsWith(":free") }
      val choice = freeChoices.firstOrNull { it.value.contains("gemma") }
        ?: freeChoices.firstOrNull()
        ?: openRouterFallback
      if (choice != null) {
        val note = ChatItem(
          kind = ChatItemKind.SYSTEM,
          text = "Google quota reached — continuing automatically with OpenRouter (${choice.name})."
        )
        currentSession.items.add(note)
        addSystemNoteView(note)
        selectOpenRouterModel(choice)
        val last = currentSession.items.lastOrNull { it.kind == ChatItemKind.USER }?.text
        if (!last.isNullOrBlank()) dispatchOpenRouterPrompt(last)
      }
    }
  }

  /**
   * The Termux relay cannot spawn a shell under Android's exec restrictions;
   * agy reports `fork/exec /data/data/com.termux/files/usr/bin/bash: permission
   * denied`. When that appears, move the workspace to the app-managed Debian
   * sandbox (which we can configure) and reconnect. Returns true when recovery
   * was triggered so callers can stop rendering the raw failure.
   */
  private fun recoverFromTermuxSandbox(text: String?, source: String): Boolean {
    if (sandboxRecoveryAttempted || local.isChecked) return false
    val message = text ?: return false
    val denied = message.contains("permission denied", ignoreCase = true)
    val termuxShell = message.contains("/data/data/com.termux", ignoreCase = true)
    if (!denied || !termuxShell) return false

    val mapped = ProjectsStore.remapLegacyPath(cwd.text.toString().trim())
    val target = if (mapped == "/root/project" || mapped.startsWith("/root/project/")) mapped else "/root/project"
    sandboxRecoveryAttempted = true
    local.isChecked = true
    cwd.setText(target)
    prefs.edit()
      .putBoolean("local_debian", true)
      .putString("cwd", target)
      .apply()

    val note = ChatItem(
      kind = ChatItemKind.SYSTEM,
      text = "The Termux relay cannot run shell commands under Android's exec restrictions " +
        "($source). Switched to the built-in Debian sandbox at $target so commands and file processing work. " +
        "If the repository is still missing there, use Home → Clone repository to fetch it into this workspace, " +
        "then re-send the last message."
    )
    currentSession.items.add(note)
    addSystemNoteView(note)
    appendLine("[recovery] Termux relay shell blocked -> Debian sandbox")
    Toast.makeText(this, "Switched to Debian sandbox — reconnecting", Toast.LENGTH_LONG).show()

    if (connected) disconnect()
    connect(resumeId = currentSession.acpSessionId)
    return true
  }

  private fun render(event: AcpEvent) {
    when (event) {
      is AcpEvent.Ready -> {
        if (event.authMethods.isNotEmpty()) {
          appendLine("Auth methods: ${event.authMethods.joinToString(", ")}")
        }
        populateOptions(event.session)
        refreshUi()
      }
      is AcpEvent.AgentText -> appendAiText(event.text)
      is AcpEvent.AgentThought -> appendThoughtChunk(event.text)
      is AcpEvent.ToolCall -> {
        if (recoverFromTermuxSandbox(listOfNotNull(event.input, event.output).joinToString("\n"), "tool")) return
        finalizeThoughtBox()
        val kind = event.kind ?: "tool"
        syncTyping("running ${event.title.take(24)}…")
        appendLine("[$kind] ${event.title}")
        event.input?.let { appendLine(it) }
        event.output?.let { appendLine(it) }

        val toolItem = ChatItem(
          id = event.id.ifBlank { java.util.UUID.randomUUID().toString() },
          kind = ChatItemKind.TOOL,
          title = event.title,
          toolKind = kind,
          status = event.status ?: "running",
          toolInput = event.input,
          toolOutput = event.output,
          expanded = false
        )
        currentSession.items.add(toolItem)
        val view = addToolCardView(toolItem)
        toolViewsById[toolItem.id] = toolItem to view
        syncEmptyHero()
        if (pinnedBottom) scrollToEnd(immediate = false)
      }
      is AcpEvent.ToolUpdate -> {
        if (recoverFromTermuxSandbox("${event.status.orEmpty()}\n${event.input.orEmpty()}\n${event.output.orEmpty()}", "tool")) return
        val head = "[${event.status ?: "update"}]"
        appendLine(head)
        event.output?.let { appendLine(it) }

        val existing = toolViewsById[event.id]
        if (existing != null) {
          val (item, view) = existing
          if (!event.status.isNullOrBlank()) item.status = event.status
          if (!event.input.isNullOrBlank()) item.toolInput = event.input
          if (!event.output.isNullOrBlank()) item.toolOutput = mergeToolOutput(item.toolOutput, event.output)
          bindToolCard(view, item)
        }
      }
      is AcpEvent.Plan -> {
        appendLine("Plan:")
        event.entries.forEach { appendLine("  $it") }
        val planItem = ChatItem(
          kind = ChatItemKind.PLAN,
          title = "Execution Plan (${event.entries.size} steps)",
          toolKind = "plan",
          status = "completed",
          detail = event.entries.joinToString("\n"),
          expanded = true
        )
        currentSession.items.add(planItem)
        addPlanCardView(planItem)
        syncEmptyHero()
        if (pinnedBottom) scrollToEnd(immediate = false)
      }
      is AcpEvent.Usage -> {
        usedTokens = event.used
        contextSize = event.size
        if (!event.cost.isNullOrBlank()) sessionCost = event.cost
        currentSession.usedTokens = event.used
        currentSession.contextSize = event.size
        syncSpendPill()
        refreshStatus()
      }
      is AcpEvent.Notice -> {
        if (recoverFromTermuxSandbox("${event.title}\n${event.description.orEmpty()}", "notice")) return
        val msg = "[${event.severity}] ${event.title}" + (event.description?.let { ": $it" } ?: "")
        appendLine(msg)
        val noteItem = ChatItem(kind = ChatItemKind.SYSTEM, text = msg)
        currentSession.items.add(noteItem)
        addSystemNoteView(noteItem)
        syncEmptyHero()
      }
      is AcpEvent.ModelChanged -> {
        selectedModelId = event.modelId
        currentSession.model = event.modelId
        AcpSessionStore.save(this, currentSession)
        refreshUi()
      }
      is AcpEvent.ModeChanged -> {
        selectedModeId = event.modeId
        currentSession.mode = event.modeId
        AcpSessionStore.save(this, currentSession)
        refreshUi()
      }
      is AcpEvent.EffortChanged -> {
        selectedEffortId = event.effortId
        currentSession.effort = event.effortId
        AcpSessionStore.save(this, currentSession)
        refreshUi()
      }
      is AcpEvent.OptionsChanged -> {
        engine.session?.let { populateOptions(it) }
        refreshUi()
      }
      is AcpEvent.CommandsChanged -> {
        availableCommands = event.commands
      }
      is AcpEvent.SessionInfoChanged -> {
        val title = event.title?.trim()
        if (!title.isNullOrBlank() && title != currentSession.title) {
          currentSession.title = title
          tvHeaderTitle.text = title
          AcpSessionStore.save(this, currentSession)
        }
      }
      is AcpEvent.PromptDone -> {
        appendLine("---")
        working = false
        finalizeActiveTurn()
        syncTyping()
        refreshGitInfo()
        refreshUi()
      }
      is AcpEvent.Error -> {
        if (recoverFromTermuxSandbox(event.message, "error")) return
        appendLine("[error] ${event.message}")
        working = false
        val errItem = ChatItem(kind = ChatItemKind.SYSTEM, text = "Error: ${event.message}")
        currentSession.items.add(errItem)
        addSystemNoteView(errItem)
        finalizeActiveTurn()
        if (isQuotaMessage(event.message)) {
          addQuotaHelpCard(engine.session?.currentModel ?: selectedModelId)
        }
        syncTyping()
        refreshUi()
      }
    }
  }

  private fun populateOptions(session: AcpSession) {
    modelChoices = session.models
    modeChoices = session.modes.filterNot { it.value == "auto" }
    effortChoices = session.effortOption?.choices.orEmpty()
    val handledIds = setOfNotNull(
      session.options.firstOrNull { it.category == "model" || it.id == "model" }?.id,
      session.options.firstOrNull { it.category == "mode" || it.id == "mode" }?.id,
      session.effortOption?.id
    )
    extraOptions = session.options.filterNot { it.id in handledIds }
    if (session.commands.isNotEmpty()) {
      availableCommands = session.commands
    }
    if (!session.title.isNullOrBlank() && currentSession.title == "New chat") {
      currentSession.title = session.title
      tvHeaderTitle.text = session.title
    }
    if (!session.currentModel.isNullOrBlank()) {
      selectedModelId = session.currentModel
      currentSession.model = session.currentModel
    }
    if (!session.currentMode.isNullOrBlank()) {
      selectedModeId = session.currentMode
      currentSession.mode = session.currentMode
    }
    val effortCurrent = session.effortOption?.current?.ifBlank { null }
    if (effortCurrent != null) {
      selectedEffortId = effortCurrent
      currentSession.effort = effortCurrent
    } else if (session.effortOption == null && connected) {
      selectedEffortId = null
    }
    for (opt in extraOptions) {
      if (opt.current.isNotBlank()) {
        currentSession.extraOptions[opt.id] = opt.current
      }
    }
    refreshUi()
  }

  private fun appendLine(line: String) {
    activityLog.append(line).append("\n")
  }

  private fun refreshUi() {
    btnConnect.text = if (connected) "Disconnect" else "Connect"
    btnConnect.isEnabled = !connecting
    host.isEnabled = !local.isChecked
    port.isEnabled = !local.isChecked

    // Update Send / Stop circular button
    if (working) {
      btnSend.text = "■"
      btnSend.setBackgroundResource(R.drawable.bg_stop)
      btnSend.setTextColor(getColor(R.color.error))
      btnSend.contentDescription = "Stop"
    } else {
      btnSend.text = "↑"
      btnSend.setBackgroundResource(R.drawable.bg_send)
      btnSend.setTextColor(getColor(R.color.on_primary))
      btnSend.contentDescription = "Send"
    }

    // Update Model, Thinking Effort & Mode pills
    val modelName = when {
      openRouterMode -> "OpenRouter"
      engineValue() == "opencode" -> modelChoices.firstOrNull { it.value == selectedModelId }?.name
        ?: selectedModelId
        ?: "OpenCode"
      else -> modelChoices.firstOrNull { it.value == selectedModelId }?.name
        ?: selectedModelId
        ?: "model"
    }
    chipModel.text = "$modelName ▾"

    val effortName = effortLabel()
    if (effortChoices.isNotEmpty() || !effortName.isNullOrBlank()) {
      chipEffort.visibility = View.VISIBLE
      chipEffort.text = "${effortName ?: "Effort"} ▾"
    } else {
      chipEffort.visibility = View.GONE
    }

    val modeName = modeChoices.firstOrNull { it.value == selectedModeId }?.name
      ?: selectedModeId
      ?: "accept-edits"
    chipMode.text = modeName

    syncSpendPill()
    refreshStatus()
  }

  private fun syncSpendPill() {
    val used = usedTokens
    val size = contextSize
    if (used != null && size != null && size > 0) {
      tvSpend.visibility = View.VISIBLE
      tvSpend.text = "⇅ ${formatCompact(used)}/${formatCompact(size)}"
    } else if (used != null && used > 0) {
      tvSpend.visibility = View.VISIBLE
      tvSpend.text = "⇅ ${formatCompact(used)}"
    } else {
      tvSpend.visibility = View.GONE
    }
  }

  private fun formatCompact(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1_000.0)
    else -> n.toString()
  }

  private fun refreshStatus() {
    if (connecting) return
    if (!connected) {
      if (status.text != "Connection failed") status.text = "Offline · tap ⚙ to connect"
      return
    }
    val engineLabelText = if (engineValue() == "opencode") "OpenCode" else "agy"
    val model = modelChoices.firstOrNull { it.value == selectedModelId }?.name ?: selectedModelId ?: "default"
    val effort = effortLabel()
    val modelLabel = if (effort != null) "$model ($effort)" else model
    val mode = modeChoices.firstOrNull { it.value == selectedModeId }?.name ?: selectedModeId ?: "default"
    val prefix = if (working) "Running" else "Connected"
    val turbo = if (prefs.getBoolean("turbo_mode", false)) " · 🚀 Turbo" else ""
    if (openRouterMode && engineValue() != "opencode") {
      status.text = "${if (working) "Running" else "Ready"} · OpenRouter · $openRouterModel"
      return
    }
    status.text = "$prefix · $engineLabelText · $modelLabel · $mode$turbo"
  }

  // ------------------------------------------------------------------ Inline Permission Card

  private fun resolvePermission(result: JSONObject) {
    val resolver = permissionResolver ?: return
    permissionResolver = null
    runOnUiThread {
      permSlot.removeAllViews()
      permSlot.visibility = View.GONE
    }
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
      val title = tool?.optString("title").orEmpty().ifBlank { "Permission required" }
      val kind = tool?.optString("kind").orEmpty()
      val command = tool?.optJSONObject("rawInput")?.optString("CommandLine").orEmpty()
      val options = params.optJSONArray("options") ?: JSONArray()
      val optionList = (0 until options.length()).mapNotNull { options.optJSONObject(it) }
      if (optionList.isEmpty()) {
        if (cont.isActive) cont.resume(cancelledOutcome())
        return@suspendCancellableCoroutine
      }

      val isExecute = kind.equals("execute", ignoreCase = true) ||
        kind.contains("command", ignoreCase = true) ||
        kind.contains("terminal", ignoreCase = true) ||
        command.isNotBlank()
      if (prefs.getBoolean("turbo_mode", false) && isExecute) {
        val allow = optionList.firstOrNull { it.optString("kind").startsWith("allow_always") }
          ?: optionList.firstOrNull { it.optString("kind").startsWith("allow") }
        val optionId = allow?.optString("optionId").orEmpty()
        if (optionId.isNotBlank()) {
          runOnUiThread {
            if (!isFinishing && !isDestroyed) appendLine("[turbo] auto-approved: $title")
          }
          if (cont.isActive) cont.resume(selectedOutcome(optionId))
          return@suspendCancellableCoroutine
        }
      }

      val reject = optionList.firstOrNull { it.optString("kind").startsWith("reject") }

      runOnUiThread {
        resolvePermission(cancelledOutcome())
        val done = AtomicBoolean(false)
        permissionResolver = { result ->
          if (done.compareAndSet(false, true) && cont.isActive) cont.resume(result)
        }

        val card = LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          setBackgroundResource(R.drawable.bg_perm_card)
          val p = AppSheet.dp(this@AcpActivity, 14)
          setPadding(p, AppSheet.dp(this@AcpActivity, 12), p, AppSheet.dp(this@AcpActivity, 12))
        }

        val head = TextView(this).apply {
          text = "🛡  Permission required"
          textSize = 12f
          setTypeface(typeface, Typeface.BOLD)
          setTextColor(getColor(R.color.primary))
        }
        card.addView(head)

        val body = TextView(this).apply {
          text = buildString {
            append(title)
            if (command.isNotBlank() && !title.contains(command)) append("\n$command")
            if (kind.isNotBlank()) append("\nKind: $kind")
          }
          textSize = 13f
          setTextColor(getColor(R.color.on_background))
          setPadding(0, AppSheet.dp(this@AcpActivity, 4), 0, AppSheet.dp(this@AcpActivity, 10))
        }
        card.addView(body)

        val btnRow = LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
        }
        optionList.forEach { option ->
          val optKind = option.optString("kind")
          val isReject = optKind.startsWith("reject")
          val pill = TextView(this).apply {
            text = optionLabel(option)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = AppSheet.dp(this@AcpActivity, 38)
            setTextColor(if (isReject) getColor(R.color.error) else getColor(R.color.on_primary))
            background = GradientDrawable().apply {
              setColor(if (isReject) getColor(R.color.stop_bg) else getColor(R.color.primary))
              cornerRadius = AppSheet.dp(this@AcpActivity, 19).toFloat()
            }
            setOnClickListener {
              AppSheet.haptic(it)
              resolvePermission(selectedOutcome(option.optString("optionId")))
            }
          }
          AppSheet.attachPress(pill)
          btnRow.addView(pill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
          ).apply { topMargin = AppSheet.dp(this@AcpActivity, 6) })
        }
        if (reject == null) {
          val cancelPill = TextView(this).apply {
            text = "Reject"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = AppSheet.dp(this@AcpActivity, 38)
            setTextColor(getColor(R.color.error))
            background = GradientDrawable().apply {
              setColor(getColor(R.color.stop_bg))
              cornerRadius = AppSheet.dp(this@AcpActivity, 19).toFloat()
            }
            setOnClickListener {
              AppSheet.haptic(it)
              resolvePermission(cancelledOutcome())
            }
          }
          AppSheet.attachPress(cancelPill)
          btnRow.addView(cancelPill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
          ).apply { topMargin = AppSheet.dp(this@AcpActivity, 6) })
        }

        card.addView(btnRow)
        permSlot.removeAllViews()
        permSlot.addView(card)
        permSlot.visibility = View.VISIBLE
        if (pinnedBottom) scrollToEnd(immediate = true)
      }
    }

  private fun selectedOutcome(optionId: String): JSONObject =
    JSONObject().put("outcome", JSONObject().put("outcome", "selected").put("optionId", optionId))

  private fun cancelledOutcome(): JSONObject =
    JSONObject().put("outcome", JSONObject().put("outcome", "cancelled"))

  private fun showSetup(error: String?) {
    val termuxCmd = "pkg install -y socat\n" +
      "export PATH=\"\$HOME/.local/bin:\$PREFIX/bin:\$PATH\"\n" +
      "export SHELL=\"\$PREFIX/bin/bash\"\n" +
      "[ -f \"\$PREFIX/lib/libtermux-exec.so\" ] && export LD_PRELOAD=\"\$PREFIX/lib/libtermux-exec.so\"\n" +
      "command -v agy >/dev/null 2>&1 || curl -fsSL https://antigravity.google/cli/install.sh | bash\n" +
      "mkdir -p ~/.gemini/antigravity-cli\n" +
      "[ -f ~/.gemini/antigravity-cli/settings.json ] && cp ~/.gemini/antigravity-cli/settings.json ~/.gemini/antigravity-cli/settings.json.bak\n" +
      "cat > ~/.gemini/antigravity-cli/settings.json <<'EOF'\n" +
      "{\"enableTerminalSandbox\": false, \"agentMode\": \"accept-edits\"}\n" +
      "EOF\n" +
      "\"\$SHELL\" -lc 'echo shell-ok'\n" +
      "agy acp --login\n" +
      "AGY=\"\$(command -v agy)\"\n" +
      "socat TCP-LISTEN:8765,bind=127.0.0.1,reuseaddr,fork EXEC:\"\$AGY acp\""

    val message = buildString {
      if (!error.isNullOrBlank()) append("Error: $error\n\n")
      append("The official engine runs the real Antigravity CLI (agy) and talks ACP.\n\n")
      if (local.isChecked) {
        append("Local Debian mode uses a private HOME inside the app sandbox. A Google login performed in Termux is NOT visible there, so `agy` still reports Authentication required.\n\n")
        append("Choose one:\n")
        append("• Enter a Gemini API key above (recommended), or\n")
        append("• Sign in with Google inside the Debian sandbox, or\n")
        append("• Tap \"Use Termux relay\" below if you already signed in through Termux.\n")
      } else {
        append("In Termux:\n")
        append(termuxCmd)
        append("\n\nThen tap Connect to 127.0.0.1:8765 and keep \"Run agent in Debian sandbox\" unchecked.")
      }
    }

    val sheet = AppSheet.show(this, "Official CLI setup", if (local.isChecked) "Local Debian sandbox" else "Termux relay")
      ?: return
    sheet.msg(message)

    if (local.isChecked) {
      sheet.pill("Sign in with Google", AppSheet.PRIMARY) {
        startActivity(Intent(this, DebianActivity::class.java).putExtra(DebianActivity.EXTRA_AUTO_LOGIN, true))
      }
      sheet.pill("Open Debian sandbox", AppSheet.QUIET) {
        startActivity(Intent(this, DebianActivity::class.java))
      }
      sheet.pill("Use Termux relay", AppSheet.QUIET) {
        local.isChecked = false
        val currentCwd = cwd.text.toString().trim()
        if (currentCwd == "/root" || currentCwd.startsWith("/root/project")) {
          cwd.setText("/data/data/com.termux/files/home")
        }
        prefs.edit()
          .putBoolean("local_debian", false)
          .putString("cwd", cwd.text.toString().trim())
          .apply()
        connectionPanel.visibility = View.VISIBLE
        refreshUi()
        Toast.makeText(this, "Termux relay selected — start socat, then tap Connect", Toast.LENGTH_LONG).show()
      }
    } else {
      sheet.pill("Copy Termux commands", AppSheet.PRIMARY) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Antigravity CLI setup", termuxCmd))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
      }
    }
    sheet.pill("Close", AppSheet.QUIET)
  }
}
