package com.antigravity.app

import android.app.AlertDialog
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
import com.antigravity.app.data.Project
import com.antigravity.app.data.ProjectsStore
import com.antigravity.app.sandbox.Debian
import java.io.File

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
    deck.addView(card("+  New project", "name a Termux workspace · its own ACP sandbox", getColor(R.color.primary)) {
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
    startActivity(Intent(this, com.antigravity.app.acp.AcpActivity::class.java).putExtra("cwd", p.path))
  }

  private fun newProjectDialog() {
    val name = EditText(this).apply { hint = "Project name" }
    val path = EditText(this).apply {
      hint = "Workspace path on the CLI machine"
      setText("/data/data/com.termux/files/home")
    }
    val box = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(48, 16, 48, 16)
      addView(name)
      addView(path)
    }
    AlertDialog.Builder(this)
      .setTitle("New project")
      .setMessage("The path must be readable by the Termux CLI.")
      .setView(box)
      .setPositiveButton("Create") { _, _ ->
        val p = ProjectsStore.add(this, name.text.toString(), path.text.toString())
        Toast.makeText(this, "Added ${p.name}", Toast.LENGTH_SHORT).show()
        buildDeck()
      }
      .setNegativeButton("Cancel", null)
      .show()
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
