package com.antigravity.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.Button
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
import com.antigravity.app.util.Markdown
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
  private lateinit var auth: AuthRepository
  private lateinit var store: ConversationStore
  private lateinit var api: InteractionsApi
  private lateinit var artifacts: ArtifactManager

  private lateinit var status: TextView
  private lateinit var btnSignIn: Button
  private lateinit var btnApiKey: Button
  private lateinit var btnNew: Button
  private lateinit var btnArtifacts: Button
  private lateinit var btnAcp: Button
  private lateinit var btnGithub: Button
  private lateinit var btnDebian: Button
  private lateinit var input: EditText
  private lateinit var btnSend: Button
  private lateinit var btnStop: Button

  private lateinit var chatScroll: ScrollView
  private lateinit var chatContainer: LinearLayout
  private lateinit var messages: TextView

  // Active AI message bubble tracking for live streaming
  private var activeAiBubbleView: View? = null
  private var activeAiTextView: TextView? = null
  private val activeAiBuffer = StringBuilder()

  private var conversationId: Long? = null
  private var interactionId: String? = null
  private var environmentId: String? = null
  private var working = false
  private val log = StringBuilder()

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

    status = findViewById(R.id.status)
    btnSignIn = findViewById(R.id.btn_signin)
    btnApiKey = findViewById(R.id.btn_apikey)
    btnNew = findViewById(R.id.btn_new)
    btnArtifacts = findViewById(R.id.btn_artifacts)
    btnAcp = findViewById(R.id.btn_acp)
    btnGithub = findViewById(R.id.btn_github)
    btnDebian = findViewById(R.id.btn_debian)
    input = findViewById(R.id.input)
    btnSend = findViewById(R.id.btn_send)
    btnStop = findViewById(R.id.btn_stop)

    chatScroll = findViewById(R.id.main_chat_scroll)
    chatContainer = findViewById(R.id.chat_container)
    messages = findViewById(R.id.messages)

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
      lifecycleScope.launch {
        conversationId = store.create("New conversation")
        interactionId = null
        environmentId = null
        log.setLength(0)
        chatContainer.removeAllViews()
        finalizeAiBubble()
        store.updateConversation(conversationId!!, status = "idle")
        refreshUi()
      }
    }
    btnArtifacts.setOnClickListener {
      if (environmentId == null) {
        Toast.makeText(this, "No environment yet", Toast.LENGTH_SHORT).show()
        return@setOnClickListener
      }
      lifecycleScope.launch {
        try {
          val tar = artifacts.download(environmentId!!, api)
          val files = artifacts.extract(tar, environmentId!!)
          val names = files.joinToString("\n") { it.name }
          runOnUiThread {
            AlertDialog.Builder(this@MainActivity).setTitle("Artifacts (${files.size})")
              .setMessage(if (names.isNotBlank()) names else "(no files)")
              .setPositiveButton("OK", null).show()
          }
        } catch (e: Exception) {
          runOnUiThread { Toast.makeText(this@MainActivity, "Artifact error: ${e.message}", Toast.LENGTH_LONG).show() }
        }
      }
    }
    btnSend.setOnClickListener {
      val text = input.text.toString().trim()
      if (text.isNotEmpty() && !working) {
        input.text.clear()
        send(text)
      }
    }
    btnStop.setOnClickListener {
      working = false
      finalizeAiBubble()
      lifecycleScope.launch { interactionId?.let { api.cancelInteraction(it) } }
      refreshUi()
    }

    setupChips()
    refreshUi()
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

  /**
   * Adds the user command to the right in a Yellow Box.
   */
  private fun addUserMessageBubble(commandText: String) {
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
   * Appends AI response to the left in a Blue Box.
   */
  private fun appendAiText(chunk: String) {
    if (chunk.isEmpty()) return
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
      activeAiBubbleView = view
      activeAiTextView = tvText
    } else {
      activeAiTextView?.text = activeAiBuffer.toString()
    }

    chatScroll.post { chatScroll.smoothScrollTo(0, chatContainer.bottom) }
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
    activeAiBubbleView = null
    activeAiTextView = null
    activeAiBuffer.setLength(0)
  }

  private fun refreshUi() {
    val email = auth.googleEmail()
    val hasKey = auth.getApiKey() != null
    status.text = when {
      email != null && hasKey -> "Signed in as $email  Env: ${environmentId ?: "none"}"
      hasKey -> "API key configured  Env: ${environmentId ?: "none"}"
      email != null -> "Signed in as $email — add a Gemini API key"
      else -> "Not authenticated"
    }
    btnSend.isEnabled = !working
    btnStop.isEnabled = working
    input.isEnabled = !working
  }

  private fun showGoogleSetupDialog() {
    val sha1 = "48:D4:0D:87:FA:D3:0A:AB:EC:5B:D0:D3:5A:C5:91:3F:7F:0B:4A:FE"
    val msg = "Google Sign-In returned DEVELOPER_ERROR (status 10).\n\n" +
      "This device or build is not registered in the Google Cloud Console OAuth consent / Android client credentials.\n\n" +
      "Package name:\ncom.antigravity.app\n\n" +
      "SHA-1:\n$sha1\n\n" +
      "Until that client exists, use a Gemini API key."
    AlertDialog.Builder(this)
      .setTitle("Google Sign-In not configured")
      .setMessage(msg)
      .setPositiveButton("Use API key") { _, _ -> promptForApiKey() }
      .setNeutralButton("Copy SHA-1") { _, _ ->
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("SHA-1", sha1))
        Toast.makeText(this, "SHA-1 copied", Toast.LENGTH_SHORT).show()
      }
      .setNegativeButton("Close", null)
      .show()
  }

  private fun promptForApiKey(message: String? = null) {
    val edit = EditText(this)
    edit.hint = "Gemini API key"
    edit.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    val builder = AlertDialog.Builder(this)
      .setTitle("Enter API key")
      .setView(edit)
      .setPositiveButton("Save") { _, _ ->
        val key = edit.text.toString().trim()
        if (key.isEmpty()) {
          Toast.makeText(this, "Key not saved", Toast.LENGTH_SHORT).show()
          return@setPositiveButton
        }
        auth.setApiKey(key)
        api = InteractionsApi(defaultClient(), auth.currentAuth())
        refreshUi()
        Toast.makeText(this, "API key saved", Toast.LENGTH_SHORT).show()
      }
      .setNegativeButton("Cancel", null)
    if (message != null) builder.setMessage(message)
    builder.show()
  }

  private fun send(text: String) {
    if (auth.getApiKey() == null) {
      promptForApiKey("Add a Gemini API key to run tasks.")
      return
    }
    working = true
    refreshUi()
    addUserMessageBubble(text)

    lifecycleScope.launch {
      if (conversationId == null) conversationId = store.create("New conversation")
      store.addMessage(conversationId!!, "user", text)
      store.updateConversation(conversationId!!, status = "running")
      val parts = listOf(InputPart("text", text = text))
      val req = CreateRequest(input = parts, environment = environmentId ?: "remote", previousInteractionId = interactionId, stream = true)
      var assistant = ""
      try {
        api.streamInteraction(req) { event ->
          when (event) {
            is InteractionEvent.Created -> {
              interactionId = event.id
              store.updateConversation(conversationId!!, interactionId = event.id)
            }
            is InteractionEvent.StepDelta -> {
              val t = event.text ?: ""
              assistant += t
              runOnUiThread { appendAiText(t) }
            }
            is InteractionEvent.Completed -> {
              environmentId = event.environmentId
              store.updateConversation(conversationId!!, environmentId = event.environmentId, status = event.status)
              if (assistant.isNotEmpty()) store.addMessage(conversationId!!, "assistant", assistant)
              else event.outputText?.let { store.addMessage(conversationId!!, "assistant", it) }
              runOnUiThread { finalizeAiBubble() }
            }
            is InteractionEvent.Error -> {
              runOnUiThread {
                appendAiText("\n[error] ${event.message}\n")
                finalizeAiBubble()
              }
            }
            else -> Unit
          }
        }
      } catch (e: Exception) {
        runOnUiThread {
          appendAiText("\n[error] ${e.message}\n")
          finalizeAiBubble()
        }
      }
      working = false
      runOnUiThread {
        finalizeAiBubble()
        refreshUi()
      }
    }
  }
}
