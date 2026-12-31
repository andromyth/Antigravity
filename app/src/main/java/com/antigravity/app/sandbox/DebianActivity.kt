package com.antigravity.app.sandbox

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.R
import com.antigravity.app.ui.SystemBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DebianActivity : AppCompatActivity() {
  companion object {
    const val EXTRA_AUTO_LOGIN = "auto_login"
  }

  private lateinit var status: TextView
  private lateinit var size: TextView
  private lateinit var log: TextView
  private lateinit var command: android.widget.EditText
  private lateinit var btnInstall: Button
  private lateinit var btnLogin: Button
  private lateinit var btnProbe: Button
  private lateinit var btnTest: Button
  private lateinit var btnRun: Button
  private lateinit var btnReport: Button
  private lateinit var btnRefresh: Button
  private val logBuffer = StringBuilder()
  private var busy = false
  private var installBusy = false
  private var loginProcess: Process? = null
  private var loginWriter: java.io.BufferedWriter? = null
  private var loginDialog: AlertDialog? = null
  private var loginCancelled = false
  private var sizeJob: Job? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_debian)
    SystemBars.apply(this)

    status = findViewById(R.id.status)
    size = findViewById(R.id.size)
    log = findViewById(R.id.log)
    command = findViewById(R.id.command)
    btnInstall = findViewById(R.id.btn_install)
    btnLogin = findViewById(R.id.btn_login)
    btnProbe = findViewById(R.id.btn_probe)
    btnTest = findViewById(R.id.btn_test)
    btnRun = findViewById(R.id.btn_run)
    btnReport = findViewById(R.id.btn_report)
    btnRefresh = findViewById(R.id.btn_refresh)

    btnInstall.setOnClickListener { install() }
    btnLogin.setOnClickListener { startGoogleLogin() }
    btnProbe.setOnClickListener { probe() }
    btnTest.setOnClickListener { testShell() }
    btnRun.setOnClickListener { runCommand() }
    btnReport.setOnClickListener { showReport() }
    btnRefresh.setOnClickListener { refresh() }

    refresh()
    if (intent.getBooleanExtra(EXTRA_AUTO_LOGIN, false)) {
      status.post { startGoogleLogin() }
    }
  }

  private fun refresh() {
    status.text = "Status: ${Debian.status(this)}"
    val root = Debian.rootfsDir(this).absolutePath
    sizeJob?.cancel()
    size.text = "Disk: calculating…  Root: $root"
    sizeJob = lifecycleScope.launch {
      val bytes = withContext(Dispatchers.IO) { Debian.sizeOf(this@DebianActivity) }
      if (!isFinishing && !isDestroyed) {
        size.text = "Disk: ${Debian.human(bytes)}  Root: $root"
      }
    }
    setBusy(busy)
  }

  private fun setBusy(b: Boolean) {
    busy = b
    btnInstall.isEnabled = !b
    btnLogin.isEnabled = !b && Debian.probeOk(this) && Debian.agyReady(this)
    btnProbe.isEnabled = !b
    btnTest.isEnabled = !b && Debian.probeOk(this)
    btnRun.isEnabled = !b && Debian.probeOk(this)
    command.isEnabled = !b && Debian.probeOk(this)
    btnReport.isEnabled = !b
    btnRefresh.isEnabled = !b
    btnInstall.text = if (b && installBusy) "Installing…" else "Install Debian 12 (bookworm)"
  }

  private fun install() {
    if (busy) return
    installBusy = true
    setBusy(true)
    appendLog("--- Debian install started ---\n")
    lifecycleScope.launch {
      val ok = withContext(Dispatchers.IO) {
        Debian.install(this@DebianActivity) { msg ->
          runOnUiThread { appendLog("$msg\n") }
        }
      }
      runOnUiThread {
        installBusy = false
        appendLog(if (ok) "--- Debian install complete ---\n" else "--- Debian install failed ---\n")
        setBusy(false)
        refresh()
        Toast.makeText(this@DebianActivity, if (ok) "Debian installed" else "Debian install failed", Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun probe() {
    if (busy) return
    setBusy(true)
    lifecycleScope.launch {
      val ok = withContext(Dispatchers.IO) {
        Debian.probe(this@DebianActivity) { msg -> runOnUiThread { appendLog("$msg\n") } }
      }
      runOnUiThread {
        setBusy(false)
        refresh()
        Toast.makeText(this@DebianActivity, if (ok) "proot probe passed" else "proot probe failed", Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun testShell() {
    if (busy) return
    setBusy(true)
    appendLog("--- guest shell test ---\n")
    lifecycleScope.launch {
      val out = StringBuilder()
      val rc = withContext(Dispatchers.IO) {
        Debian.runGuest(
          this@DebianActivity,
          "uname -a; cat /etc/os-release 2>/dev/null | grep PRETTY_NAME; whoami; command -v apt; command -v git",
          out,
          60
        )
      }
      runOnUiThread {
        appendLog(out.toString())
        appendLog("\nexit=$rc\n")
        setBusy(false)
        refresh()
      }
    }
  }

  private fun runCommand() {
    if (busy) return
    val cmd = command.text.toString().trim()
    if (cmd.isEmpty()) {
      Toast.makeText(this, "Enter a command", Toast.LENGTH_SHORT).show()
      return
    }
    if (cmd.contains("agy acp --login")) {
      command.setText("")
      startGoogleLogin()
      return
    }
    setBusy(true)
    appendLog("\n$ $cmd\n")
    lifecycleScope.launch {
      val out = StringBuilder()
      val rc = withContext(Dispatchers.IO) { Debian.runGuest(this@DebianActivity, cmd, out, 300) }
      runOnUiThread {
        appendLog(out.toString())
        if (out.isNotEmpty() && !out.endsWith("\n")) appendLog("\n")
        appendLog("[exit=$rc]\n")
        setBusy(false)
        refresh()
      }
    }
  }

  private fun startGoogleLogin() {
    if (busy || isFinishing || isDestroyed) return
    if (!Debian.probeOk(this) || !Debian.agyReady(this)) {
      Toast.makeText(this, "Install Debian and the agent engine first", Toast.LENGTH_LONG).show()
      return
    }

    setBusy(true)
    loginCancelled = false
    appendLog("\n--- Google sign-in (agy acp --login) ---\n")
    appendLog("Waiting for the Google sign-in link…\n")

    val pad = (16 * resources.displayMetrics.density).toInt()
    val layout = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(pad, pad, pad, pad)
    }
    val statusView = TextView(this).apply {
      text = "Waiting for the sign-in link…"
      textSize = 12f
      setTextIsSelectable(true)
    }
    val linkView = TextView(this).apply {
      text = ""
      textSize = 12f
      setTextColor(getColor(R.color.primary))
      setTextIsSelectable(true)
    }
    val codeInput = EditText(this).apply {
      hint = "Paste the code shown after Google sign-in"
      inputType = InputType.TYPE_CLASS_TEXT
      setSingleLine(true)
    }
    layout.addView(statusView)
    layout.addView(linkView)
    layout.addView(codeInput)

    val dialog = AlertDialog.Builder(this)
      .setTitle("Sign in with Google")
      .setView(layout)
      .setPositiveButton("Submit code", null)
      .setNegativeButton("Cancel", null)
      .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val code = codeInput.text.toString().trim()
        if (code.isEmpty()) {
          codeInput.error = "Paste the code"
          return@setOnClickListener
        }
        val writer = loginWriter
        if (writer == null) {
          statusView.text = "Sign-in process is not running. Start again."
          return@setOnClickListener
        }
        try {
          writer.write(code)
          writer.write("\n")
          writer.flush()
          statusView.text = "Code submitted — waiting for agy to finish…"
          appendLog("Code submitted; waiting for agy…\n")
        } catch (e: Exception) {
          statusView.text = "Could not submit code: ${e.message}"
        }
      }
      dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
        cancelGoogleLogin()
        dialog.dismiss()
      }
    }
    dialog.setOnDismissListener {
      if (!loginCancelled && loginProcess?.isAlive == true) cancelGoogleLogin()
    }
    loginDialog = dialog
    dialog.show()

    lifecycleScope.launch {
      val process = try {
        withContext(Dispatchers.IO) {
          val pb = Debian.agyProcess(this@DebianActivity, "exec /usr/local/bin/agy acp --login")
          pb.environment().remove("DISPLAY")
          pb.start()
        }
      } catch (e: Exception) {
        runOnUiThread { finishLogin(-1, "Could not start agy login: ${e.message}") }
        return@launch
      }
      loginProcess = process
      val writer = try {
        process.outputStream.bufferedWriter()
      } catch (e: Exception) {
        runCatching { process.destroyForcibly() }
        loginProcess = null
        runOnUiThread { finishLogin(-1, "Could not open agy login input: ${e.message}") }
        return@launch
      }
      loginWriter = writer
      val reader = process.inputStream.bufferedReader()
      val urlRegex = Regex("""https://accounts\.google\.com/[^\s"'<>]+""")
      val output = StringBuilder()
      var urlFound = false

      val readJob = launch(Dispatchers.IO) {
        try {
          var line: String?
          while (reader.readLine().also { line = it } != null) {
            val text = line ?: continue
            output.append(text).append('\n')
            runOnUiThread {
              if (!isFinishing && !isDestroyed) appendLog("$text\n")
            }
            if (!urlFound) {
              val match = urlRegex.find(output)
              if (match != null) {
                urlFound = true
                val url = match.value.trimEnd('.', ',', ')', ']', '}')
                runOnUiThread {
                  if (isFinishing || isDestroyed) return@runOnUiThread
                  statusView.text = "Open the link, sign in, then paste the code below."
                  linkView.text = url
                  linkView.setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                  }
                }
              }
            }
          }
        } catch (_: Exception) {}
      }

      var rc = -1
      try {
        rc = withContext(Dispatchers.IO) { process.waitFor() }
        readJob.join()
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        runOnUiThread { finishLogin(-1, "agy login failed: ${e.message}") }
        return@launch
      }
      runOnUiThread { finishLogin(rc) }
    }
  }

  private fun finishLogin(rc: Int, error: String? = null) {
    if (isFinishing || isDestroyed) return
    loginProcess = null
    loginWriter = null
    loginDialog?.dismiss()
    loginDialog = null
    setBusy(false)
    when {
      error != null -> {
        appendLog("[error] $error\n")
        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
      }
      loginCancelled -> appendLog("--- Google sign-in cancelled ---\n")
      rc == 0 -> {
        appendLog("--- Google sign-in complete ---\n")
        Toast.makeText(this, "Signed in", Toast.LENGTH_LONG).show()
      }
      else -> {
        appendLog("--- Google sign-in failed (exit=$rc) ---\n")
        Toast.makeText(this, "Sign-in failed (exit=$rc)", Toast.LENGTH_LONG).show()
      }
    }
    refresh()
  }

  private fun cancelGoogleLogin() {
    loginCancelled = true
    runCatching { loginWriter?.close() }
    loginWriter = null
    runCatching { loginProcess?.destroyForcibly() }
    loginProcess = null
  }

  private fun showReport() {
    val pre = Debian.preflightReport(this).ifBlank { "(no preflight report)" }
    val probe = runCatching { File(Debian.dir(this), "probe-report.txt").readText() }.getOrDefault("(no probe report)")
    val crash = runCatching { File(filesDir, "last_crash.txt").readText() }
      .getOrDefault("")
      .takeIf { it.isNotBlank() }
    val message = buildString {
      append("Preflight:\n$pre\n\nProbe:\n$probe")
      if (crash != null) append("\n\nLast crash:\n$crash")
    }
    AlertDialog.Builder(this)
      .setTitle("Sandbox report")
      .setMessage(message)
      .setPositiveButton("Close", null)
      .show()
  }

  private fun appendLog(s: String) {
    logBuffer.append(s)
    log.text = logBuffer.toString()
    val parent = log.parent
    if (parent is android.widget.ScrollView) parent.post { parent.fullScroll(android.view.View.FOCUS_DOWN) }
  }

  override fun onDestroy() {
    cancelGoogleLogin()
    super.onDestroy()
  }
}
