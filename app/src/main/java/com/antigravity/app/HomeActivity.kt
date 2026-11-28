package com.antigravity.app

import android.app.AlertDialog
import android.app.ProgressDialog
import android.net.Uri
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.antigravity.app.data.Project
import com.antigravity.app.data.ProjectsStore
import com.antigravity.app.sandbox.Debian
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeActivity : AppCompatActivity() {
  private lateinit var deck: LinearLayout
  private lateinit var status: TextView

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

    setContentView(R.layout.activity_home)
    deck = findViewById(R.id.deck)
    status = findViewById(R.id.status)
    buildDeck()
  }

  override fun onResume() {
    super.onResume()
    if (::deck.isInitialized) buildDeck()
  }

  private fun buildDeck() {
    deck.removeAllViews()
    addSection("Projects")
    val projects = ProjectsStore.list(this)
    for (p in projects) deck.addView(projectCard(p))
    deck.addView(card("＋  Clone repository", "clone a Git repository into local device storage", getColor(R.color.primary)) {
      cloneRepositoryDialog()
    })
    deck.addView(card("+  New project", "create a private on-device workspace", getColor(R.color.primary)) {
      newProjectDialog()
    })

    addSection("Engines")
    deck.addView(card("Agent chat (ACP)", "official Antigravity CLI · tools · plans · permissions", getColor(R.color.primary)) {
      startActivity(Intent(this, com.antigravity.app.acp.AcpActivity::class.java))
    })
    deck.addView(card("Cloud engine", "managed Gemini agent · artifacts", getColor(R.color.primary)) {
      startActivity(Intent(this, MainActivity::class.java))
    })

    addSection("Tools")
    deck.addView(card("GitHub Actions (PAT)", "dispatch workflows · list runs · any repo the token allows", getColor(R.color.primary)) {
      startActivity(Intent(this, com.antigravity.app.github.GithubActivity::class.java))
    })
    deck.addView(card("Debian sandbox (proot)", "Debian 12 · apt · git · local network bridge", getColor(R.color.primary)) {
      startActivity(Intent(this, com.antigravity.app.sandbox.DebianActivity::class.java))
    })

    val gh = getSharedPreferences("github_settings", MODE_PRIVATE).getString("pat", null)
    status.text = "Debian: ${Debian.status(this)}  ·  GitHub PAT: ${if (gh.isNullOrBlank()) "not set" else "saved"}  ·  ACP relay: 127.0.0.1:8765"
  }

  private fun addSection(title: String) {
    val tv = TextView(this).apply {
      text = title
      textSize = 12f
      alpha = 0.6f
      letterSpacing = 0.12f
      setPadding(4, dp(18), 4, dp(8))
    }
    deck.addView(tv)
  }

  private fun projectCard(p: Project): View {
    val v = card(p.name, p.path, getColor(R.color.primary)) {
      openProject(p)
    }
    v.setOnLongClickListener {
      AlertDialog.Builder(this)
        .setTitle("Project")
        .setMessage("Remove \"${p.name}\" from the deck?\n\nThe folder stays on disk.")
        .setPositiveButton("Remove") { _, _ ->
          ProjectsStore.remove(this, p)
          buildDeck()
        }
        .setNegativeButton("Cancel", null)
        .show()
      true
    }
    return v
  }

  private fun openProject(p: Project) {
    val localWorkspace = p.path == "/root/project" || p.path.startsWith("/root/project/")
    startActivity(Intent(this, com.antigravity.app.acp.AcpActivity::class.java)
      .putExtra("cwd", p.path)
      .putExtra("local_debian", localWorkspace))
  }

  private fun newProjectDialog() {
    val name = EditText(this).apply { hint = "Project name" }
    AlertDialog.Builder(this)
      .setTitle("New local project")
      .setMessage("Creates a workspace in this app's private storage.")
      .setView(name)
      .setPositiveButton("Create", null)
      .setNegativeButton("Cancel", null)
      .create().also { dialog ->
        dialog.setOnShowListener {
          dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val folder = safeFolderName(name.text.toString())
            if (folder.isBlank()) {
              name.error = "Enter a valid project name"
              return@setOnClickListener
            }
            val dir = File(File(filesDir, "projects"), folder)
            if (dir.exists() || !dir.mkdirs()) {
              name.error = "That project already exists or cannot be created"
              return@setOnClickListener
            }
            val project = ProjectsStore.add(this, folder, "/root/project/$folder")
            dialog.dismiss()
            Toast.makeText(this, "Created ${project.name}", Toast.LENGTH_SHORT).show()
            buildDeck()
          }
        }
        dialog.show()
      }
  }

  private fun cloneRepositoryDialog() {
    val url = EditText(this).apply {
      hint = "https://github.com/owner/repository.git"
      setSingleLine(true)
      inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
    }
    AlertDialog.Builder(this)
      .setTitle("Clone repository")
      .setMessage("The repository will be cloned into this device's private projects folder.")
      .setView(url)
      .setPositiveButton("Clone", null)
      .setNegativeButton("Cancel", null)
      .create().also { dialog ->
        dialog.setOnShowListener {
          dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val remote = url.text.toString().trim()
            val parsed = runCatching { Uri.parse(remote) }.getOrNull()
            if (parsed == null || parsed.scheme != "https" || parsed.host?.equals("github.com", ignoreCase = true) != true || !parsed.userInfo.isNullOrBlank()) {
              url.error = "Enter a GitHub HTTPS repository URL"
              return@setOnClickListener
            }
            val folder = safeFolderName(parsed.lastPathSegment.orEmpty().removeSuffix(".git"))
            if (folder.isBlank()) {
              url.error = "Repository name is missing"
              return@setOnClickListener
            }
            dialog.dismiss()
            cloneRepository(remote, folder)
          }
        }
        dialog.show()
      }
  }

  private fun safeFolderName(value: String): String =
    value.trim().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('.', '-', '_')

  private fun shellQuote(value: String): String =
    "'" + value.replace("'", "'\\''") + "'"

  private fun cloneRepository(remote: String, folder: String) {
    val projects = File(filesDir, "projects")
    val target = File(projects, folder)
    val guestTarget = "/root/project/$folder"
    if (target.exists()) {
      Toast.makeText(this, "A project named $folder already exists", Toast.LENGTH_LONG).show()
      return
    }

    val progress = ProgressDialog(this).apply {
      setTitle("Cloning $folder")
      setMessage("Preparing the local Debian Git environment…")
      setProgressStyle(ProgressDialog.STYLE_SPINNER)
      setCancelable(false)
      show()
    }

    lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        try {
          if (!projects.exists() && !projects.mkdirs()) {
            return@withContext false to "Cannot create local projects folder"
          }
          if (!Debian.aptReady(this@HomeActivity) || !Debian.probeOk(this@HomeActivity)) {
            val ready = Debian.install(this@HomeActivity) { message ->
              runOnUiThread { if (!isFinishing) progress.setMessage(message) }
            }
            if (!ready || !Debian.aptReady(this@HomeActivity)) {
              return@withContext false to "Debian Git environment is not ready. ${Debian.status(this@HomeActivity)}"
            }
          }
          val command = "set -e; if [ -n \"\$GH_TOKEN\" ]; then " +
            "AUTH=\$(printf %s \"x-access-token:\$GH_TOKEN\" | base64 -w0); " +
            "git -c http.extraheader=\"AUTHORIZATION: basic \$AUTH\" clone -- ${shellQuote(remote)} ${shellQuote(guestTarget)}; " +
            "else git clone -- ${shellQuote(remote)} ${shellQuote(guestTarget)}; fi"
          val output = StringBuilder()
          val code = Debian.runGuest(this@HomeActivity, command, output, 900)
          if (code == 0 && File(target, ".git").isDirectory) {
            true to guestTarget
          } else {
            target.deleteRecursively()
            false to output.toString().takeLast(1800).ifBlank { "git clone exited with code $code" }
          }
        } catch (e: Exception) {
          target.deleteRecursively()
          false to (e.message ?: e.javaClass.simpleName)
        }
      }
      progress.dismiss()
      if (result.first) {
        val project = ProjectsStore.add(this@HomeActivity, folder, result.second)
        Toast.makeText(this@HomeActivity, "Cloned ${project.name}", Toast.LENGTH_SHORT).show()
        buildDeck()
        startActivity(Intent(this@HomeActivity, com.antigravity.app.acp.AcpActivity::class.java)
          .putExtra("cwd", project.path)
          .putExtra("local_debian", true))
      } else {
        AlertDialog.Builder(this@HomeActivity)
          .setTitle("Clone failed")
          .setMessage(result.second)
          .setPositiveButton("OK", null)
          .show()
      }
    }
  }

  private fun card(title: String, subtitle: String, accent: Int, onClick: () -> Unit): View {
    val density = resources.displayMetrics.density
    val box = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(20), dp(18), dp(20), dp(18))
      background = GradientDrawable().apply {
        cornerRadius = 24f * density
        setColor(getColor(R.color.surface))
        setStroke((1 * density).toInt(), accent and 0x33FFFFFF)
      }
      elevation = 2f * density
      isClickable = true
      isFocusable = true
      setOnClickListener { onClick() }
      layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
      ).apply { bottomMargin = dp(12) }
    }
    box.addView(TextView(this).apply {
      text = title
      textSize = 18f
      setTextColor(getColor(R.color.on_background))
      setTypeface(typeface, android.graphics.Typeface.BOLD)
    })
    box.addView(TextView(this).apply {
      text = subtitle
      textSize = 12f
      alpha = 0.65f
      setPadding(0, dp(6), 0, 0)
    })
    return box
  }

  private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
