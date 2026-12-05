package com.antigravity.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Project(val name: String, val path: String)

object ProjectsStore {
  private const val PREFS = "projects_store"
  private const val KEY = "projects"
  private const val TERMUX_HOME = "/data/data/com.termux/files/home"

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun isTermuxPath(path: String): Boolean =
    path == "/data/data/com.termux" || path.startsWith("/data/data/com.termux/")

  /**
   * Termux lives in a different Android UID, so its private home is neither
   * readable nor executable by this app. Map any legacy Termux workspace onto
   * the app-managed Debian workspace, preserving the subdirectory.
   */
  fun remapLegacyPath(path: String): String {
    if (!isTermuxPath(path)) return path
    if (path == "/data/data/com.termux" || path == TERMUX_HOME) return "/root/project"
    if (path.startsWith("$TERMUX_HOME/")) {
      val rel = path.removePrefix("$TERMUX_HOME/").trim('/')
      return if (rel.isEmpty()) "/root/project" else "/root/project/$rel"
    }
    val base = path.trimEnd('/').substringAfterLast('/').ifBlank { "workspace" }
    return "/root/project/$base"
  }

  fun list(c: Context): List<Project> {
    seed(c)
    val raw = prefs(c).getString(KEY, "[]") ?: "[]"
    val parsed = try {
      val arr = JSONArray(raw)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val name = o.optString("name", "")
        val path = o.optString("path", "")
        if (name.isBlank() || path.isBlank()) null else Project(name, path)
      }
    } catch (_: Exception) {
      emptyList()
    }
    // Legacy installs point at Termux workspaces the sandbox cannot reach.
    // Move every one of them (not just the home) to /root/project/<subpath>.
    var changed = false
    val migrated = parsed.map { p ->
      val mapped = remapLegacyPath(p.path)
      if (mapped != p.path) {
        changed = true
        p.copy(path = mapped)
      } else {
        p
      }
    }
    if (changed) save(c, migrated)
    return migrated
  }

  fun seed(c: Context) {
    if (prefs(c).getString(KEY, null) != null) return
    save(c, listOf(Project("default", "/root/project")))
  }

  fun add(c: Context, name: String, path: String): Project {
    val clean = name.trim().ifBlank { "project" }
    val dir = remapLegacyPath(path.trim().ifBlank { "/root/project" })
    list(c).firstOrNull { it.path == dir }?.let { return it }
    val project = Project(clean, dir)
    save(c, list(c) + project)
    return project
  }

  fun remove(c: Context, project: Project) {
    save(c, list(c).filterNot { it.path == project.path })
  }

  private fun save(c: Context, projects: List<Project>) {
    val arr = JSONArray()
    for (p in projects) {
      arr.put(JSONObject().put("name", p.name).put("path", p.path))
    }
    prefs(c).edit().putString(KEY, arr.toString()).apply()
  }
}
