package com.antigravity.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.data.ArtifactManager
import com.antigravity.app.data.AuthRepository
import com.antigravity.app.data.ConversationStore
import com.antigravity.app.data.CreateRequest
import com.antigravity.app.data.InputPart
import com.antigravity.app.data.InteractionEvent
import com.antigravity.app.data.InteractionsApi
import com.antigravity.app.data.defaultClient
import com.antigravity.app.ui.AppSheet
import com.antigravity.app.util.Markdown
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
  private lateinit var auth: AuthRepository
  private lateinit var store: ConversationStore
  private lateinit var api: InteractionsApi
  private lateinit var artifacts: ArtifactManager

  private lateinit var btnBack: TextView
  private lateinit var tvHeaderTitle: TextView
  private lateinit var status: TextView
  private lateinit var btnSessions: TextView
  private lateinit var btnNew: TextView
  private lateinit var btnSignIn: TextView
  private lateinit var btnApiKey: TextView
  private lateinit var btnArtifacts: TextView
  private lateinit var btnAcp: TextView
  private lateinit var btnGithub: TextView
  private lateinit var btnDebian: TextView
  private lateinit var input: EditText
  private lateinit var btnPalette: TextView
  private lateinit var btnSend: TextView

  private lateinit var emptyHero: LinearLayout
  private lateinit var heroTitle: TextView
  private lateinit var chatScroll: ScrollView
  private lateinit var chatContainer: LinearLayout
  private lateinit var messages: TextView
  private lateinit var scrollPill: TextView

  // Active AI & Thinking bubble state
  private var activeAiTextView: TextView? = null
  private val activeAiBuffer = StringBuilder()

  private var activeThoughtView: View? = null
  private val activeThoughtBuffer = StringBuilder()
  private var activeThoughtExpanded = false
  private val stepTypesByIndex = mutableMapOf<Int, String>()

  private val conversationIds = mutableListOf<Long>()
  private var conversationId: Long? = null
  private var interactionId: String? = null
  private var environmentId: String? = null
  private var working = false
  private var pinnedBottom = true
  private var progScroll = false
  private var lastScrollY = 0

  private val signInLauncher = registerForActivityResult(StartActivityForResult()) { result ->
    try {
      val account = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        .getResult(ApiException::class.java)
      auth.setGoogleSignedIn(account.email)
      refreshUi()
      Toast.makeText(this, "Signed in as ${account.email}", Toast.LENGTH_SHORT).show()
      if (auth.getApiKey() == null) {
        promptForApiKey("Signed in as ${account.email}.\n\nAntigravity still needs a Gemini API key to run tasks.")
      }
    } catch (e: ApiException) {
      if (e.statusCode == 10) showGoogleSetupDialog()
      else Toast.makeText(this, "Google sign-in failed (${e.statusCode}): ${e.message}", Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
      Toast.makeText(this, "Google sign-in failed: ${e.message}", Toast.LENGTH_LONG).show()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val crashFile = File(filesDir, "last_crash.txt")
    if (crashFile.exists()) {
      val trace = runCatching { crashFile.readText() }.getOrDefault("(unreadable crash log)")
      crashFile.delete()
      val tv = TextView(this).apply {
        text = "Last crash:\n\n$trace"
        textSize = 11f
        setTextIsSelectable(true)
        setPadding(32, 32, 32, 32)
      }
      setContentView(ScrollView(this).apply { addView(tv) })
      return
    }

    setContentView(R.layout.activity_main)
    auth = AuthRepository(applicationContext)
    store = ConversationStore()
    api = InteractionsApi(defaultClient(), auth.currentAuth())
    artifacts = ArtifactManager(applicationContext)

    btnBack = findViewById(R.id.btn_back)
    tvHeaderTitle = findViewById(R.id.tv_header_title)
    status = findViewById(R.id.status)
    btnSessions = findViewById(R.id.btn_sessions)
    btnNew = findViewById(R.id.btn_new)
    btnSignIn = findViewById(R.id.btn_signin)
    btnApiKey = findViewById(R.id.btn_apikey)
    btnArtifacts = findViewById(R.id.btn_artifacts)
    btnAcp = findViewById(R.id.btn_acp)
    btnGithub = findViewById(R.id.btn_github)
    btnDebian = findViewById(R.id.btn_debian)
    input = findViewById(R.id.input)
    btnPalette = findViewById(R.id.btn_palette)
    btnSend = findViewById(R.id.btn_send)

    emptyHero = findViewById(R.id.empty_hero)
    heroTitle = findViewById(R.id.hero_title)
    chatScroll = findViewById(R.id.main_chat_scroll)
    chatContainer = findViewById(R.id.chat_container)
    messages = findViewById(R.id.messages)
    scrollPill = findViewById(R.id.scroll_pill)

    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    heroTitle.text = "Good " + when {
      h < 5 -> "evening"
      h < 12 -> "morning"
      h < 18 -> "afternoon"
      else -> "evening"
    }

    btnBack.setOnClickListener {
      AppSheet.haptic(it)
      finish()
    }
    AppSheet.attachPress(btnBack)

    btnSessions.setOnClickListener {
      AppSheet.haptic(it)
      showConversationsSheet()
    }
    AppSheet.attachPress(btnSessions)

    btnSignIn.setOnClickListener {
      try {
        val intent = auth.signInClient(this).signInIntent
        signInLauncher.launch(intent)
      } catch (e: Exception) {
        Toast.makeText(this, "Google Sign-In unavailable: ${e.message}", Toast.LENGTH_LONG).show()
      }
    }
    btnApiKey.setOnClickListener { promptForApiKey() }
    btnAcp.setOnClickListener {
      startActivity(Intent(this, com.antigravity.app.acp.AcpActivity::class.java))
    }
    btnGithub.setOnClickListener {
      startActivity(Intent(this, com.antigravity.app.github.GithubActivity::class.java))
    }
    btnDebian.setOnClickListener {
      startActivity(Intent(this, com.antigravity.app.sandbox.DebianActivity::class.java))
    }
    btnNew.setOnClickListener {
      AppSheet.haptic(it)
      startNewConversation()
    }
    AppSheet.attachPress(btnNew)

    btnArtifacts.setOnClickListener { showArtifacts() }

    btnPalette.setOnClickListener {
      AppSheet.haptic(it)
      showMenuSheet()
    }
    AppSheet.attachPress(btnPalette)

    btnSend.setOnClickListener {
      AppSheet.haptic(it)
      if (working) {
        working = false
        finalizeThoughtBox()
        finalizeAiBubble()
        lifecycleScope.launch { interactionId?.let { api.cancelInteraction(it) } }
        refreshUi()
      } else {
        val text = input.text.toString().trim()
        if (text.isNotEmpty()) {
          input.text.clear()
          send(text)
        }
      }
    }
    AppSheet.attachPress(btnSend)

    setupScrolling()
    setupChips()
    refreshUi()
  }

  private fun setupScrolling() {
    chatScroll.viewTreeObserver.addOnScrollChangedListener {
      val prev = lastScrollY
      val y = chatScroll.scrollY
      lastScrollY = y
      if (progScroll) return@addOnScrollChangedListener
      pinnedBottom = if (y < prev - 8) false else isAtBottom()
      syncScrollPill()
    }

    chatScroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
      if ((bottom - top) != (oldBottom - oldTop) && pinnedBottom && !isFinishing && !isDestroyed) {
        chatScroll.post { scrollToEnd(immediate = true) }
      }
    }

    chatScroll.setOnTouchListener { _, ev ->
      if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) progScroll = false
      false
    }

    scrollPill.setOnClickListener {
      AppSheet.haptic(it)
      pinnedBottom = true
      syncScrollPill()
      scrollToEnd(immediate = false)
    }
    AppSheet.attachPress(scrollPill)
  }

  private fun isAtBottom(): Boolean {
    val child = chatScroll.getChildAt(0) ?: return true
    return child.bottom - (chatScroll.height + chatScroll.scrollY) <= AppSheet.dp(this, 36)
  }

  private fun syncScrollPill() {
    val show = chatContainer.childCount > 1 && !pinnedBottom && !isAtBottom()
    scrollPill.visibility = if (show) View.VISIBLE else View.GONE
  }

  private fun scrollToEnd(immediate: Boolean = false) {
    chatScroll.post {
      val child = chatScroll.getChildAt(0) ?: return@post
      val targetY = maxOf(0, child.bottom - chatScroll.height)
      progScroll = true
      if (immediate) chatScroll.scrollTo(0, targetY)
      else chatScroll.smoothScrollTo(0, targetY)
      lastScrollY = targetY
      chatScroll.postDelayed({ progScroll = false }, 220)
    }
  }

  private fun setupChips() {
    findViewById<View>(R.id.chip_main_review)?.setOnClickListener {
      setPrompt("Please review the code in this workspace, identify bugs, code smells, performance bottlenecks, and propose clean fixes.")
    }
    findViewById<View>(R.id.chip_main_commit)?.setOnClickListener {
      setPrompt("Please review the recent changes and draft a concise, clear Conventional Commit message.")
    }
    findViewById<View>(R.id.chip_main_pr)?.setOnClickListener {
      setPrompt("Please draft a comprehensive GitHub Pull Request description: title, summary of changes, problem solved, and test verification.")
    }
    findViewById<View>(R.id.chip_main_tour)?.setOnClickListener {
      setPrompt("Please explain the architecture and file structure of this project.")
    }
  }

  private fun setPrompt(text: String) {
    input.setText(text)
    input.setSelection(text.length)
    input.requestFocus()
  }

  private fun startNewConversation() {
    lifecycleScope.launch {
      val id = store.create("New conversation")
      conversationIds.add(0, id)
      conversationId = id
      interactionId = null
      environmentId = null
      tvHeaderTitle.text = "Cloud Agent"
      clearTranscriptViews()
      store.updateConversation(id, status = "idle")
      refreshUi()
    }
  }

  private fun clearTranscriptViews() {
    chatContainer.removeAllViews()
    chatContainer.addView(messages)
    finalizeThoughtBox()
    finalizeAiBubble()
    emptyHero.visibility = View.VISIBLE
    scrollPill.visibility = View.GONE
  }

  private fun showConversationsSheet() {
    lifecycleScope.launch {
      val sheet = AppSheet.show(this@MainActivity, "Cloud conversations", "Switch or start a new chat") ?: return@launch
      sheet.row("＋", "New conversation", "start a fresh cloud session", getColor(R.color.primary)) {
        sheet.dismiss()
        startNewConversation()
      }
      for (id in conversationIds) {
        val conv = store.get(id) ?: continue
        val msgs = store.messages(id)
        val active = id == conversationId
        sheet.row(
          if (active) "●" else "💬",
          conv.title,
          "${msgs.size} messages · ${conv.status}",
          getColor(R.color.primary),
          active = active
        ) {
          sheet.dismiss()
          loadConversation(id)
        }
      }
      sheet.pill("Close", AppSheet.QUIET)
    }
  }

  private fun loadConversation(id: Long) {
    lifecycleScope.launch {
      val conv = store.get(id) ?: return@launch
      val msgs = store.messages(id)
      conversationId = id
      interactionId = conv.interactionId
      environmentId = conv.environmentId
      tvHeaderTitle.text = conv.title
      clearTranscriptViews()
      if (msgs.isNotEmpty()) {
        emptyHero.visibility = View.GONE
        for (m in msgs) {
          if (m.role == "user") addUserMessageBubble(m.content)
          else {
            appendAiText(m.content)
            finalizeAiBubble()
          }
        }
      }
      refreshUi()
    }
  }

  private fun showMenuSheet() {
    val sheet = AppSheet.show(this, "Cloud menu", "Session & environment actions") ?: return
    sheet.row("＋", "New conversation", "reset context and environment", getColor(R.color.primary)) {
      sheet.dismiss()
      startNewConversation()
    }
    sheet.row("≡", "Conversations", "switch between cloud chats", getColor(R.color.primary)) {
      sheet.dismiss()
      showConversationsSheet()
    }
    sheet.row("📦", "Show artifacts", "download & extract sandbox output", getColor(R.color.primary)) {
      sheet.dismiss()
      showArtifacts()
    }
    sheet.row("⚡", "Official CLI (ACP)", "switch to local Debian / Termux agent", getColor(R.color.primary)) {
      sheet.dismiss()
      startActivity(Intent(this, com.antigravity.app.acp.AcpActivity::class.java))
    }
    sheet.row("🔑", "Gemini API key", "configure or update key", getColor(R.color.primary)) {
      sheet.dismiss()
      promptForApiKey()
    }
    sheet.pill("Close", AppSheet.QUIET)
  }

  private fun showArtifacts() {
    if (environmentId == null) {
      Toast.makeText(this, "No environment yet", Toast.LENGTH_SHORT).show()
      return
    }
    lifecycleScope.launch {
      try {
        val tar = artifacts.download(environmentId!!, api)
        val files = artifacts.extract(tar, environmentId!!)
        val names = files.joinToString("\n") { it.name }
        runOnUiThread {
          AppSheet.show(this@MainActivity, "Artifacts (${files.size})", environmentId)
            ?.msg(if (names.isNotBlank()) names else "(no files)")
            ?.pill("Close", AppSheet.QUIET)
        }
      } catch (e: Exception) {
        runOnUiThread { Toast.makeText(this@MainActivity, "Artifact error: ${e.message}", Toast.LENGTH_LONG).show() }
      }
    }
  }

  /**
   * Adds the user command to the right in a Yellow Box.
   */
  private fun addUserMessageBubble(commandText: String) {
    emptyHero.visibility = View.GONE
    val view = layoutInflater.inflate(R.layout.item_chat_user, chatContainer, false)
    val tvText = view.findViewById<TextView>(R.id.tv_user_text)
    val tvTime = view.findViewById<TextView>(R.id.tv_user_time)

    tvText.text = commandText
    tvTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    chatContainer.addView(view)
    if (pinnedBottom) scrollToEnd(immediate = false)
  }

  /**
   * Expandable Thinking Box (collapsed by default, click to expand).
   */
  private fun appendThoughtText(chunk: String) {
    if (chunk.isEmpty()) return
    emptyHero.visibility = View.GONE
    activeThoughtBuffer.append(chunk)

    if (activeThoughtView == null) {
      val v = layoutInflater.inflate(R.layout.item_chat_thought, chatContainer, false)
      activeThoughtExpanded = false
      v.findViewById<LinearLayout>(R.id.thought_card).setOnClickListener {
        AppSheet.haptic(it)
        activeThoughtExpanded = !activeThoughtExpanded
        updateThoughtBox(v, activeThoughtBuffer.toString(), activeThoughtExpanded, working)
      }
      chatContainer.addView(v)
      activeThoughtView = v
    }
    activeThoughtView?.let { updateThoughtBox(it, activeThoughtBuffer.toString(), activeThoughtExpanded, true) }
    if (pinnedBottom) scrollToEnd(immediate = false)
  }

  private fun updateThoughtBox(v: View, text: String, expanded: Boolean, streaming: Boolean) {
    val tvLabel = v.findViewById<TextView>(R.id.tv_thought_label)
    val tvChevron = v.findViewById<TextView>(R.id.tv_thought_chevron)
    val tvPreview = v.findViewById<TextView>(R.id.tv_thought_preview)
    val tvBody = v.findViewById<TextView>(R.id.tv_thought_body)

    tvLabel.text = if (streaming) "THINKING…" else "THINKING"
    tvChevron.text = if (expanded) "▾" else "▸"

    if (expanded) {
      tvPreview.visibility = View.GONE
      tvBody.visibility = View.VISIBLE
      val clean = text.trim().ifEmpty { "…" }
      tvBody.text = if (streaming) "$clean▍" else clean
    } else {
      tvBody.visibility = View.GONE
      if (streaming) {
        tvPreview.visibility = View.VISIBLE
        val win = text.trim().takeLast(240)
        tvPreview.text = if (win.isEmpty()) "…" else "$win▍"
      } else {
        tvPreview.visibility = View.GONE
      }
    }
  }

  private fun finalizeThoughtBox() {
    val v = activeThoughtView
    if (v != null) {
      val capturedText = activeThoughtBuffer.toString()
      var capturedExpanded = activeThoughtExpanded
      updateThoughtBox(v, capturedText, capturedExpanded, false)
      v.findViewById<LinearLayout>(R.id.thought_card).setOnClickListener {
        AppSheet.haptic(it)
        capturedExpanded = !capturedExpanded
        updateThoughtBox(v, capturedText, capturedExpanded, false)
      }
    }
    activeThoughtView = null
    activeThoughtBuffer.setLength(0)
    activeThoughtExpanded = false
  }

  /**
   * Appends AI response to the left in a Blue Box.
   */
  private fun appendAiText(chunk: String) {
    if (chunk.isEmpty()) return
    emptyHero.visibility = View.GONE
    finalizeThoughtBox()
    activeAiBuffer.append(chunk)

    if (activeAiTextView == null) {
      val view = layoutInflater.inflate(R.layout.item_chat_ai, chatContainer, false)
      val tvText = view.findViewById<TextView>(R.id.tv_ai_text)
      val tvModel = view.findViewById<TextView>(R.id.tv_ai_model)
      val btnCopy = view.findViewById<TextView>(R.id.btn_ai_copy)

      tvModel.text = "· Cloud Agent"

      btnCopy.setOnClickListener {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("AI response", tvText.text))
        Toast.makeText(this, "Copied response to clipboard", Toast.LENGTH_SHORT).show()
      }

      tvText.text = activeAiBuffer.toString()
      chatContainer.addView(view)
      activeAiTextView = tvText
    } else {
      activeAiTextView?.text = activeAiBuffer.toString()
    }

    if (pinnedBottom) scrollToEnd(immediate = false)
  }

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
    activeAiTextView = null
    activeAiBuffer.setLength(0)
  }

  private fun refreshUi() {
    val email = auth.googleEmail()
    val hasKey = auth.getApiKey() != null
    status.text = when {
      email != null && hasKey -> "Signed in as $email · Env: ${environmentId ?: "none"}"
      hasKey -> "API key ready · Env: ${environmentId ?: "none"}"
      email != null -> "Signed in as $email — add Gemini API key"
      else -> "Not authenticated"
    }
    if (working) {
      btnSend.text = "■"
      btnSend.setBackgroundResource(R.drawable.bg_stop)
      btnSend.setTextColor(getColor(R.color.error))
    } else {
      btnSend.text = "↑"
      btnSend.setBackgroundResource(R.drawable.bg_send)
      btnSend.setTextColor(getColor(R.color.on_primary))
    }
  }

  private fun showGoogleSetupDialog() {
    val sha1 = "48:D4:0D:87:FA:D3:0A:AB:EC:5B:D0:D3:5A:C5:91:3F:7F:0B:4A:FE"
    val msg = "Google Sign-In returned DEVELOPER_ERROR (status 10).\n\n" +
      "Package: com.antigravity.app\nSHA-1: $sha1\n\nUse a Gemini API key until an OAuth Android client is configured."
    AppSheet.show(this, "Google Sign-In not configured")
      ?.msg(msg)
      ?.pill("Use API key", AppSheet.PRIMARY) { promptForApiKey() }
      ?.pill("Copy SHA-1", AppSheet.QUIET) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("SHA-1", sha1))
        Toast.makeText(this, "SHA-1 copied", Toast.LENGTH_SHORT).show()
      }
      ?.pill("Close", AppSheet.QUIET)
  }

  private fun promptForApiKey(message: String? = null) {
    val sheet = AppSheet.show(this, "Enter Gemini API key", message) ?: return
    val edit = sheet.input("Gemini API key")
    edit.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    sheet.pill("Save", AppSheet.PRIMARY, autoDismiss = false) {
      val key = edit.text.toString().trim()
      if (key.isEmpty()) {
        Toast.makeText(this, "Key not saved", Toast.LENGTH_SHORT).show()
        return@pill
      }
      auth.setApiKey(key)
      api = InteractionsApi(defaultClient(), auth.currentAuth())
      refreshUi()
      sheet.dismiss()
      Toast.makeText(this, "API key saved", Toast.LENGTH_SHORT).show()
    }
    sheet.pill("Cancel", AppSheet.QUIET)
  }

  private fun send(text: String) {
    if (auth.getApiKey() == null) {
      promptForApiKey("Add a Gemini API key to run tasks.")
      return
    }
    working = true
    pinnedBottom = true
    refreshUi()
    addUserMessageBubble(text)

    lifecycleScope.launch {
      if (conversationId == null) {
        val title = text.trim().replace(Regex("\\s+"), " ").take(40)
        val id = store.create(title)
        conversationIds.add(0, id)
        conversationId = id
        tvHeaderTitle.text = title
      }
      store.addMessage(conversationId!!, "user", text)
      store.updateConversation(conversationId!!, status = "running")
      val parts = listOf(InputPart("text", text = text))
      val req = CreateRequest(input = parts, environment = environmentId ?: "remote", previousInteractionId = interactionId, stream = true)
      var assistant = ""
      stepTypesByIndex.clear()

      try {
        api.streamInteraction(req) { event ->
          when (event) {
            is InteractionEvent.Created -> {
              interactionId = event.id
              store.updateConversation(conversationId!!, interactionId = event.id)
            }
            is InteractionEvent.StepStart -> {
              val st = event.stepType?.lowercase(Locale.ROOT).orEmpty()
              stepTypesByIndex[event.index] = st
            }
            is InteractionEvent.StepDelta -> {
              val t = event.text ?: ""
              val dt = event.deltaType?.lowercase(Locale.ROOT).orEmpty()
              val st = stepTypesByIndex[event.index].orEmpty()
              val isThought = dt.contains("thought") || dt.contains("reason") || st.contains("thought") || st.contains("reason")
              if (isThought) {
                runOnUiThread { appendThoughtText(t) }
              } else {
                assistant += t
                runOnUiThread { appendAiText(t) }
              }
            }
            is InteractionEvent.StepStop -> {
              val st = stepTypesByIndex[event.index].orEmpty()
              if (st.contains("thought") || st.contains("reason")) {
                runOnUiThread { finalizeThoughtBox() }
              }
            }
            is InteractionEvent.Completed -> {
              environmentId = event.environmentId
              store.updateConversation(conversationId!!, environmentId = event.environmentId, status = event.status)
              if (assistant.isNotEmpty()) store.addMessage(conversationId!!, "assistant", assistant)
              else event.outputText?.let {
                store.addMessage(conversationId!!, "assistant", it)
                runOnUiThread { appendAiText(it) }
              }
              runOnUiThread {
                finalizeThoughtBox()
                finalizeAiBubble()
              }
            }
            is InteractionEvent.Error -> {
              runOnUiThread {
                finalizeThoughtBox()
                appendAiText("\n[error] ${event.message}\n")
                finalizeAiBubble()
              }
            }
            else -> Unit
          }
        }
      } catch (e: Exception) {
        runOnUiThread {
          finalizeThoughtBox()
          appendAiText("\n[error] ${e.message}\n")
          finalizeAiBubble()
        }
      }
      working = false
      runOnUiThread {
        finalizeThoughtBox()
        finalizeAiBubble()
        refreshUi()
      }
    }
  }
}
