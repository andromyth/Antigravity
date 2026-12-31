package com.antigravity.app.github

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.R
import com.antigravity.app.ui.SystemBars
import com.antigravity.app.data.GithubApi
import com.antigravity.app.data.defaultClient
import kotlinx.coroutines.launch

class GithubActivity : AppCompatActivity() {
  private lateinit var status: TextView
  private lateinit var pat: EditText
  private lateinit var owner: EditText
  private lateinit var repo: EditText
  private lateinit var workflow: EditText
  private lateinit var ref: EditText
  private lateinit var inputs: EditText
  private lateinit var log: TextView

  private val prefs by lazy { getSharedPreferences("github_settings", Context.MODE_PRIVATE) }
  private val logBuffer = StringBuilder()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_github)
    SystemBars.apply(this)

    status = findViewById(R.id.status)
    pat = findViewById(R.id.pat)
    owner = findViewById(R.id.owner)
    repo = findViewById(R.id.repo)
    workflow = findViewById(R.id.workflow)
    ref = findViewById(R.id.ref)
    inputs = findViewById(R.id.inputs)
    log = findViewById(R.id.log)

    pat.setText(prefs.getString("pat", "").orEmpty())
    owner.setText(prefs.getString("owner", "").orEmpty())
    repo.setText(prefs.getString("repo", "").orEmpty())
    workflow.setText(prefs.getString("workflow", "").orEmpty())
    ref.setText(prefs.getString("ref", "main").orEmpty())
    refreshStatus()

    findViewById<Button>(R.id.btn_save_token).setOnClickListener { saveToken() }
    findViewById<Button>(R.id.btn_verify).setOnClickListener { verify() }
    findViewById<Button>(R.id.btn_list_workflows).setOnClickListener { listWorkflows() }
    findViewById<Button>(R.id.btn_runs).setOnClickListener { listRuns() }
    findViewById<Button>(R.id.btn_trigger).setOnClickListener { trigger() }
    findViewById<Button>(R.id.btn_help).setOnClickListener { showHelp() }
  }

  private fun apiOrNull(): GithubApi? {
    val token = pat.text.toString().trim()
    if (token.isEmpty()) {
      Toast.makeText(this, "Enter a GitHub PAT first", Toast.LENGTH_SHORT).show()
      return null
    }
    return GithubApi(defaultClient(), token)
  }

  private fun save() {
    prefs.edit()
      .putString("pat", pat.text.toString().trim())
      .putString("owner", owner.text.toString().trim())
      .putString("repo", repo.text.toString().trim())
      .putString("workflow", workflow.text.toString().trim())
      .putString("ref", ref.text.toString().trim())
      .apply()
  }

  private fun saveToken() {
    val token = pat.text.toString().trim()
    if (token.isEmpty()) {
      prefs.edit().remove("pat").apply()
      status.text = "No token saved"
      Toast.makeText(this, "Token cleared", Toast.LENGTH_SHORT).show()
      return
    }
    save()
    status.text = "Token saved locally"
    Toast.makeText(this, "Token saved locally", Toast.LENGTH_SHORT).show()
  }

  private fun refreshStatus() {
    val hasToken = pat.text.toString().trim().isNotEmpty()
    val hasRepo = owner.text.toString().trim().isNotEmpty() && repo.text.toString().trim().isNotEmpty()
    status.text = when {
      hasToken && hasRepo -> "Ready: ${owner.text.toString().trim()}/${repo.text.toString().trim()}"
      hasToken -> "Token ready — enter owner and repo"
      else -> "No token saved"
    }
  }

  private fun verify() {
    val api = apiOrNull() ?: return
    lifecycleScope.launch {
      try {
        val user = api.verify()
        val o = owner.text.toString().trim()
        val r = repo.text.toString().trim()
        val pushLine = if (o.isNotEmpty() && r.isNotEmpty()) {
          val info = runCatching { api.getRepo(o, r) }.getOrNull()
          when (info?.optJSONObject("permissions")?.optBoolean("push")) {
            true -> "Push access: yes for $o/$r\n"
            false -> "Push access: NO for $o/$r — token needs Contents: Read and write\n"
            null -> "Push access: could not verify $o/$r\n"
          }
        } else {
          ""
        }
        runOnUiThread {
          status.text = "Authenticated as ${user.login}"
          appendLog("Authenticated as ${user.login}${if (user.name != null) " (${user.name})" else ""}\n")
          if (pushLine.isNotEmpty()) appendLog(pushLine)
        }
      } catch (e: Exception) {
        runOnUiThread { appendLog("[error] ${e.message}\n") }
      }
    }
  }

  private fun listWorkflows() {
    val api = apiOrNull() ?: return
    val o = owner.text.toString().trim()
    val r = repo.text.toString().trim()
    if (o.isEmpty() || r.isEmpty()) {
      Toast.makeText(this, "Enter owner and repo", Toast.LENGTH_SHORT).show()
      return
    }
    lifecycleScope.launch {
      try {
        val workflows = api.listWorkflows(o, r)
        runOnUiThread {
          if (workflows.isEmpty()) appendLog("No workflows found in $o/$r\n")
          else {
            appendLog("Workflows in $o/$r:\n")
            workflows.forEach { appendLog("${it.name}  —  ${it.path}  [${it.state}]\n") }
            if (workflow.text.toString().trim().isEmpty()) workflow.setText(workflows.first().path)
          }
        }
      } catch (e: Exception) {
        runOnUiThread { appendLog("[error] ${e.message}\n") }
      }
    }
  }

  private fun listRuns() {
    val api = apiOrNull() ?: return
    val o = owner.text.toString().trim()
    val r = repo.text.toString().trim()
    if (o.isEmpty() || r.isEmpty()) {
      Toast.makeText(this, "Enter owner and repo", Toast.LENGTH_SHORT).show()
      return
    }
    val w = workflow.text.toString().trim().takeIf { it.isNotEmpty() }
    lifecycleScope.launch {
      try {
        val runs = api.listRuns(o, r, w)
        runOnUiThread {
          if (runs.isEmpty()) appendLog("No recent runs\n")
          else runs.forEach {
            appendLog("#${it.id} ${it.name ?: "workflow"}  ${it.status} ${it.conclusion ?: ""}  ${it.htmlUrl ?: ""}\n")
          }
        }
      } catch (e: Exception) {
        runOnUiThread { appendLog("[error] ${e.message}\n") }
      }
    }
  }

  private fun trigger() {
    val api = apiOrNull() ?: return
    val o = owner.text.toString().trim()
    val r = repo.text.toString().trim()
    val w = workflow.text.toString().trim()
    val branch = ref.text.toString().trim()
    if (o.isEmpty() || r.isEmpty() || w.isEmpty() || branch.isEmpty()) {
      Toast.makeText(this, "Owner, repo, workflow and ref are required", Toast.LENGTH_SHORT).show()
      return
    }
    val rawInputs = inputs.text.toString().trim().takeIf { it.isNotEmpty() }
    save()
    lifecycleScope.launch {
      try {
        if (rawInputs != null) org.json.JSONObject(rawInputs)
        api.trigger(o, r, w, branch, rawInputs)
        runOnUiThread { appendLog("Dispatched $w on $o/$r @ $branch\n") }
      } catch (e: Exception) {
        runOnUiThread { appendLog("[error] ${e.message}\n") }
      }
    }
  }

  private fun appendLog(s: String) {
    logBuffer.append(s)
    log.text = logBuffer.toString()
  }

  private fun showHelp() {
    AlertDialog.Builder(this)
      .setTitle("GitHub PAT scopes")
      .setMessage(
        "Fine-grained token:\n" +
          "• Repository access: select the target repos (or all accessible)\n" +
          "• Permissions → Contents: Read and write (required for push)\n" +
          "• Permissions → Actions: Read and write (workflow dispatch and runs)\n" +
          "• Permissions → Workflows: Read and write (only if editing workflow files)\n\n" +
          "Classic token:\n" +
          "• repo scope (clone, commit, and push)\n" +
          "• workflow scope (only if editing workflow files)\n\n" +
          "The app passes the token to git through a temporary GitHub HTTP header, so push works without embedding the token in the remote URL. " +
          "You can dispatch a workflow on any repo where your account has write access. " +
          "The workflow must have a workflow_dispatch trigger. The token is stored only in this app's private storage and is sent only to api.github.com and github.com."
      )
      .setPositiveButton("OK", null)
      .show()
  }
}
