package com.antigravity.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Project(val name: String, val path: String)

object ProjectsStore {
  private const val PREFS = "projects_store"
  private const val KEY = "projects"

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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
    // Legacy installs seeded the (unusable) Termux home. Move the default
    // project to the app-managed Debian workspace the agent can actually read.
    var changed = false
    val migrated = parsed.map { p ->
      if (p.path == "/data/data/com.termux/files/home") {
        changed = true
        p.copy(path = "/root/project")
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
    val dir = path.trim().ifBlank { "/root/project" }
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
