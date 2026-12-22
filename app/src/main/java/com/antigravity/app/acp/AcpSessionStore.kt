package com.antigravity.app.acp

import android.content.Context
import com.antigravity.app.data.ChatAttachment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class ChatItemKind {
  USER, AI, THOUGHT, TOOL, PLAN, SYSTEM
}

data class ChatItem(
  val id: String = UUID.randomUUID().toString(),
  val kind: ChatItemKind,
  var text: String = "",
  var title: String? = null,
  var detail: String? = null,
  var toolInput: String? = null,
  var toolOutput: String? = null,
  var status: String? = null,
  var toolKind: String? = null,
  var model: String? = null,
  val attachments: List<ChatAttachment> = emptyList(),
  val timestamp: Long = System.currentTimeMillis(),
  var expanded: Boolean = false
)

data class StoredAcpSession(
  val id: String = UUID.randomUUID().toString(),
  var acpSessionId: String? = null,
  var title: String = "New chat",
  var cwd: String,
  var model: String? = null,
  var mode: String? = null,
  var effort: String? = null,
  val extraOptions: MutableMap<String, String> = mutableMapOf(),
  var engine: String? = null,
  var usedTokens: Long? = null,
  var contextSize: Long? = null,
  var updatedAt: Long = System.currentTimeMillis(),
  val items: MutableList<ChatItem> = mutableListOf()
)

object AcpSessionStore {
  /**
   * Stable lexical identity for a workspace path. Do not resolve against the
   * Android host filesystem: /root/project paths belong to the Debian guest.
   */
  fun workspaceKey(path: String): String {
    val raw = path.trim().replace('\\', '/')
    if (raw.isEmpty()) return ""
    val absolute = raw.startsWith("/")
    val parts = mutableListOf<String>()
    for (part in raw.split('/')) {
      when (part) {
        "", "." -> Unit
        ".." -> {
          if (parts.isNotEmpty() && parts.last() != "..") {
            parts.removeAt(parts.lastIndex)
          } else if (!absolute) {
            parts.add("..")
          }
        }
        else -> parts.add(part)
      }
    }
    val joined = parts.joinToString("/")
    return if (absolute) "/$joined".ifBlank { "/" } else joined.ifBlank { "." }
  }

  private fun dir(context: Context): File =
    File(context.filesDir, "acp_sessions").apply { mkdirs() }

  private fun fileFor(context: Context, id: String): File {
    val safe = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
    return File(dir(context), "$safe.json")
  }

  fun list(context: Context, cwdFilter: String? = null): List<StoredAcpSession> {
    val files = dir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
    val out = mutableListOf<StoredAcpSession>()
    for (f in files) {
      val s = runCatching { parseSession(JSONObject(f.readText())) }.getOrNull() ?: continue
      if (cwdFilter == null || workspaceKey(s.cwd) == workspaceKey(cwdFilter)) {
        out.add(s)
      }
    }
    return out.sortedByDescending { it.updatedAt }
  }

  fun latestForCwd(context: Context, cwd: String): StoredAcpSession? =
    list(context, cwd).firstOrNull()

  fun load(context: Context, id: String): StoredAcpSession? {
    val f = fileFor(context, id)
    if (!f.isFile) return null
    return runCatching { parseSession(JSONObject(f.readText())) }.getOrNull()
  }

  @Synchronized
  fun save(context: Context, session: StoredAcpSession) {
    session.cwd = workspaceKey(session.cwd)
    session.updatedAt = System.currentTimeMillis()
    val obj = toJson(session)
    val f = fileFor(context, session.id)
    val tmp = File(f.parentFile, "${f.name}.tmp")
    runCatching {
      tmp.writeText(obj.toString())
      if (!tmp.renameTo(f)) {
        f.writeText(obj.toString())
        tmp.delete()
      }
    }
  }

  @Synchronized
  fun delete(context: Context, id: String) {
    val session = load(context, id)
    if (session != null) {
      val root = runCatching { File(context.filesDir, "chat_attachments").canonicalFile }.getOrNull()
      if (root != null) {
        for (item in session.items) {
          for (attachment in item.attachments) {
            runCatching {
              val file = File(attachment.localPath).canonicalFile
              if (file.path.startsWith(root.path + File.separator)) file.delete()
            }
          }
        }
      }
    }
    runCatching { fileFor(context, id).delete() }
  }

  @Synchronized
  fun rename(context: Context, id: String, newTitle: String) {
    val s = load(context, id) ?: return
    val clean = newTitle.trim()
    if (clean.isEmpty()) return
    s.title = clean
    save(context, s)
  }

  fun deriveTitle(firstPrompt: String): String {
    val line = firstPrompt.trim().replace(Regex("\\s+"), " ")
    return if (line.length <= 44) line else line.take(43).trimEnd() + "…"
  }

  fun relativeTime(ts: Long, now: Long = System.currentTimeMillis()): String {
    val diff = maxOf(0L, now - ts) / 1000L
    return when {
      diff < 60 -> "just now"
      diff < 3600 -> "${diff / 60}m ago"
      diff < 86400 -> "${diff / 3600}h ago"
      else -> "${diff / 86400}d ago"
    }
  }

  fun buildResumeContext(items: List<ChatItem>, maxChars: Int = 2400): String? {
    val relevant = items.filter { it.kind == ChatItemKind.USER || it.kind == ChatItemKind.AI }
    if (relevant.isEmpty()) return null
    val tail = relevant.takeLast(6)
    val sb = StringBuilder("[Previous conversation context]\n")
    for (item in tail) {
      val role = if (item.kind == ChatItemKind.USER) "User" else "Assistant"
      val snippet = item.text.trim().take(400)
      sb.append("$role: $snippet\n")
    }
    return sb.toString().take(maxChars)
  }

  private fun toJson(s: StoredAcpSession): JSONObject {
    val arr = JSONArray()
    for (item in s.items) {
      arr.put(JSONObject().apply {
        put("id", item.id)
        put("kind", item.kind.name)
        put("text", item.text)
        item.title?.let { put("title", it) }
        item.detail?.let { put("detail", it) }
        item.toolInput?.let { put("toolInput", it) }
        item.toolOutput?.let { put("toolOutput", it) }
        item.status?.let { put("status", it) }
        item.toolKind?.let { put("toolKind", it) }
        item.model?.let { put("model", it) }
        if (item.attachments.isNotEmpty()) {
          put("attachments", JSONArray().apply {
            for (attachment in item.attachments) put(attachment.toJson())
          })
        }
        put("timestamp", item.timestamp)
        put("expanded", item.expanded)
      })
    }
    return JSONObject().apply {
      put("id", s.id)
      s.acpSessionId?.let { put("acpSessionId", it) }
      put("title", s.title)
      put("cwd", s.cwd)
      s.model?.let { put("model", it) }
      s.mode?.let { put("mode", it) }
      s.effort?.let { put("effort", it) }
      s.engine?.let { put("engine", it) }
      if (s.extraOptions.isNotEmpty()) {
        put("extraOptions", JSONObject(s.extraOptions as Map<*, *>))
      }
      s.usedTokens?.let { put("usedTokens", it) }
      s.contextSize?.let { put("contextSize", it) }
      put("updatedAt", s.updatedAt)
      put("items", arr)
    }
  }

  private fun parseSession(obj: JSONObject): StoredAcpSession {
    val arr = obj.optJSONArray("items") ?: JSONArray()
    val items = mutableListOf<ChatItem>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      val kind = runCatching { ChatItemKind.valueOf(o.optString("kind")) }.getOrNull() ?: continue
      val attachments = mutableListOf<ChatAttachment>()
      o.optJSONArray("attachments")?.let { attArr ->
        for (j in 0 until attArr.length()) {
          attArr.optJSONObject(j)?.let { ChatAttachment.fromJson(it) }?.let { attachments.add(it) }
        }
      }
      val item = ChatItem(
        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
        kind = kind,
        text = o.optString("text"),
        title = o.optString("title").ifBlank { null },
        detail = o.optString("detail").ifBlank { null },
        toolInput = o.optString("toolInput").ifBlank { null },
        toolOutput = o.optString("toolOutput").ifBlank { null },
        status = o.optString("status").ifBlank { null },
        toolKind = o.optString("toolKind").ifBlank { null },
        model = o.optString("model").ifBlank { null },
        attachments = attachments,
        timestamp = o.optLong("timestamp", System.currentTimeMillis()),
        expanded = o.optBoolean("expanded", false)
      )
      migrateLegacyToolDetail(item)
      items.add(item)
    }
    val extraOptions = mutableMapOf<String, String>()
    obj.optJSONObject("extraOptions")?.let { eo ->
      val keys = eo.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val v = eo.optString(k).ifBlank { null }
        if (v != null) extraOptions[k] = v
      }
    }
    return StoredAcpSession(
      id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
      acpSessionId = obj.optString("acpSessionId").ifBlank { null },
      title = obj.optString("title").ifBlank { "New chat" },
      cwd = workspaceKey(obj.optString("cwd")),
      model = obj.optString("model").ifBlank { null },
      mode = obj.optString("mode").ifBlank { null },
      effort = obj.optString("effort").ifBlank { null },
      extraOptions = extraOptions,
      engine = obj.optString("engine").ifBlank { null },
      usedTokens = if (obj.has("usedTokens") && !obj.isNull("usedTokens")) obj.optLong("usedTokens") else null,
      contextSize = if (obj.has("contextSize") && !obj.isNull("contextSize")) obj.optLong("contextSize") else null,
      updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
      items = items
    )
  }

  /**
   * Older builds stored tool input and output concatenated in [ChatItem.detail]
   * with `input:` / `output:` prefixes, repeating input on every update. Split
   * those back apart so old sessions render in the separate INPUT/OUTPUT blocks.
   */
  private fun migrateLegacyToolDetail(item: ChatItem) {
    if (item.kind != ChatItemKind.TOOL) return
    if (!item.toolInput.isNullOrBlank() || !item.toolOutput.isNullOrBlank()) return
    val detail = item.detail?.takeIf { it.isNotBlank() } ?: return
    if (!detail.contains("input: ") && !detail.contains("output: ")) return

    var input: String? = null
    val outputLines = mutableListOf<String>()
    for (rawLine in detail.lineSequence()) {
      val line = rawLine.trimEnd()
      val trimmed = line.trim()
      when {
        trimmed.startsWith("input: ") -> {
          if (input == null) input = formatLegacyInput(trimmed.removePrefix("input: ").trim())
        }
        trimmed.startsWith("output: ") -> {
          val parsed = formatLegacyOutput(trimmed.removePrefix("output: ").trim())
          if (parsed.isNotBlank() && outputLines.none { it.contains(parsed) || parsed.contains(it) }) {
            outputLines.add(parsed)
          }
        }
        trimmed.isNotEmpty() -> outputLines.add(line)
      }
    }
    if (input.isNullOrBlank() && outputLines.isEmpty()) return
    item.toolInput = input?.takeIf { it.isNotBlank() }
    item.toolOutput = outputLines.joinToString("\n").trim().takeIf { it.isNotBlank() }
    item.detail = null
  }

  private fun formatLegacyInput(raw: String): String {
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
    val keys = obj.keys()
    val out = mutableListOf<String>()
    while (keys.hasNext()) {
      val key = keys.next()
      val value = obj.opt(key)
      val text = if (value == null || value == JSONObject.NULL) "null" else value.toString()
      out.add("$key: $text")
    }
    return out.joinToString("\n").ifBlank { raw }
  }

  private fun formatLegacyOutput(raw: String): String {
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
    for (key in listOf("output", "stdout", "text", "content", "result")) {
      val value = obj.opt(key)
      if (value != null && value != JSONObject.NULL) {
        val text = value.toString().trimEnd()
        if (text.isNotBlank()) return text
      }
    }
    return raw
  }
}
