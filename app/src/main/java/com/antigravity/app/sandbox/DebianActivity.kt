package com.antigravity.app.sandbox

import android.app.AlertDialog
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DebianActivity : AppCompatActivity() {
  private lateinit var status: TextView
  private lateinit var size: TextView
  private lateinit var log: TextView
  private lateinit var command: android.widget.EditText
  private lateinit var btnInstall: Button
  private lateinit var btnProbe: Button
  private lateinit var btnTest: Button
  private lateinit var btnRun: Button
  private lateinit var btnReport: Button
  private lateinit var btnRefresh: Button
  private val logBuffer = StringBuilder()
  private var busy = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_debian)

    status = findViewById(R.id.status)
    size = findViewById(R.id.size)
    log = findViewById(R.id.log)
    command = findViewById(R.id.command)
    btnInstall = findViewById(R.id.btn_install)
    btnProbe = findViewById(R.id.btn_probe)
    btnTest = findViewById(R.id.btn_test)
    btnRun = findViewById(R.id.btn_run)
    btnReport = findViewById(R.id.btn_report)
    btnRefresh = findViewById(R.id.btn_refresh)

    btnInstall.setOnClickListener { install() }
    btnProbe.setOnClickListener { probe() }
    btnTest.setOnClickListener { testShell() }
    btnRun.setOnClickListener { runCommand() }
    btnReport.setOnClickListener { showReport() }
    btnRefresh.setOnClickListener { refresh() }

    refresh()
  }

  private fun refresh() {
    status.text = "Status: ${Debian.status(this)}"
    size.text = "Disk: ${Debian.human(Debian.sizeOf(this))}  Root: ${Debian.rootfsDir(this).absolutePath}"
    setBusy(busy)
  }

  private fun setBusy(b: Boolean) {
    busy = b
    btnInstall.isEnabled = !b
    btnProbe.isEnabled = !b
    btnTest.isEnabled = !b && Debian.probeOk(this)
    btnRun.isEnabled = !b && Debian.probeOk(this)
    command.isEnabled = !b && Debian.probeOk(this)
    btnReport.isEnabled = !b
    btnRefresh.isEnabled = !b
    btnInstall.text = if (b) "Installing…" else "Install Debian 12 (bookworm)"
  }

  private fun install() {
    if (busy) return
    setBusy(true)
    appendLog("--- Debian install started ---\n")
    lifecycleScope.launch {
      val ok = withContext(Dispatchers.IO) {
        Debian.install(this@DebianActivity) { msg ->
          runOnUiThread { appendLog("$msg\n") }
        }
      }
      runOnUiThread {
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

  private fun showReport() {
    val pre = Debian.preflightReport(this).ifBlank { "(no preflight report)" }
    val probe = runCatching { File(Debian.dir(this), "probe-report.txt").readText() }.getOrDefault("(no probe report)")
    AlertDialog.Builder(this)
      .setTitle("Sandbox report")
      .setMessage("Preflight:\n$pre\n\nProbe:\n$probe")
      .setPositiveButton("Close", null)
      .show()
  }

  private fun appendLog(s: String) {
    logBuffer.append(s)
    log.text = logBuffer.toString()
    val parent = log.parent
    if (parent is android.widget.ScrollView) parent.post { parent.fullScroll(android.view.View.FOCUS_DOWN) }
  }
}
