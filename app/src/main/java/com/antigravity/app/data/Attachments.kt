package com.antigravity.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * One file picked in a chat composer. The bytes are copied into app-private
 * storage immediately so a provider can never revoke them mid-send, and so a
 * stored session can render its attachments again after a restart.
 */
data class ChatAttachment(
  val id: String = UUID.randomUUID().toString(),
  val name: String,
  val mimeType: String,
  val size: Long,
  val localPath: String,
  val kind: Kind,
  val width: Int = 0,
  val height: Int = 0
) {
  enum class Kind { IMAGE, TEXT, AUDIO, VIDEO, ARCHIVE, FILE }

  fun toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("name", name)
    put("mimeType", mimeType)
    put("size", size)
    put("localPath", localPath)
    put("kind", kind.name)
    put("width", width)
    put("height", height)
  }

  companion object {
    fun fromJson(o: JSONObject): ChatAttachment? {
      val path = o.optString("localPath")
      if (path.isBlank()) return null
      val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrDefault(Kind.FILE)
      return ChatAttachment(
        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
        name = o.optString("name").ifBlank { "attachment" },
        mimeType = o.optString("mimeType").ifBlank { "application/octet-stream" },
        size = o.optLong("size"),
        localPath = path,
        kind = kind,
        width = o.optInt("width"),
        height = o.optInt("height")
      )
    }
  }
}

/**
 * Picker -> app storage pipeline shared by the ACP and Cloud chats.
 *
 * Files of any type are accepted. Images are downscaled to a bounded JPEG so a
 * 12 MP camera shot does not become a huge base64 part. Everything else is
 * streamed to disk under a hard per-file cap. When the active workspace is the
 * local Debian project, non-image files are also staged inside it so the agent
 * can open them with its own file tools.
 */
object Attachments {
  const val MAX_FILE_BYTES = 20L * 1024L * 1024L
  const val MAX_BATCH_BYTES = 50L * 1024L * 1024L
  const val MAX_ATTACHMENTS = 10
  const val TEXT_INLINE_BYTES = 512L * 1024L

  private const val MAX_IMAGE_EDGE = 1600
  private const val IMAGE_QUALITY = 85

  private val TEXT_EXTENSIONS = setOf(
    "txt", "md", "markdown", "json", "jsonc", "xml", "yaml", "yml", "csv", "tsv",
    "log", "ini", "conf", "cfg", "toml", "properties", "env", "kt", "kts", "java",
    "py", "js", "jsx", "ts", "tsx", "c", "h", "cpp", "cc", "cxx", "hpp", "cs",
    "go", "rs", "rb", "php", "swift", "m", "mm", "sh", "bash", "zsh", "fish",
    "sql", "html", "htm", "css", "scss", "sass", "less", "gradle", "dockerfile",
    "makefile", "cmake", "patch", "diff", "svg", "vue", "svelte"
  )

  fun fromUri(context: Context, uri: Uri): ChatAttachment {
    val resolver = context.contentResolver
    val mime = (resolver.getType(uri) ?: "application/octet-stream")
      .lowercase(Locale.ROOT)
      .ifBlank { "application/octet-stream" }
    val displayName = queryName(context, uri)

    if (mime.startsWith("image/")) {
      val image = runCatching { downscaleImage(context, uri) }.getOrNull()
      if (image != null) {
        val dims = imageDimensions(image)
        return ChatAttachment(
          name = withImageExtension(displayName),
          mimeType = "image/jpeg",
          size = image.length(),
          localPath = image.absolutePath,
          kind = ChatAttachment.Kind.IMAGE,
          width = dims.first,
          height = dims.second
        )
      }
      // Not decodable (SVG, some HEIC providers) — fall through as a plain file.
    }

    val dir = attachmentDir(context)
    val target = File(dir, "f_" + UUID.randomUUID().toString().replace("-", "") + extensionFor(displayName, mime))
    var total = 0L
    try {
      val input = resolver.openInputStream(uri) ?: throw IOException("provider returned no data")
      input.use { ins ->
        FileOutputStream(target).use { out ->
          val buffer = ByteArray(32 * 1024)
          var n: Int
          while (ins.read(buffer).also { n = it } > 0) {
            total += n
            if (total > MAX_FILE_BYTES) throw IOException("$displayName exceeds the 20 MB limit")
            out.write(buffer, 0, n)
          }
        }
      }
    } catch (e: Exception) {
      target.delete()
      throw e
    }
    if (total <= 0L) {
      target.delete()
      throw IOException("the selected file is empty")
    }

    val kind = if (mime.startsWith("image/")) ChatAttachment.Kind.FILE else kindFor(mime, displayName)
    return ChatAttachment(
      name = displayName,
      mimeType = mime,
      size = total,
      localPath = target.absolutePath,
      kind = kind
    )
  }

  fun base64(attachment: ChatAttachment): String? {
    val file = File(attachment.localPath)
    if (!file.isFile) return null
    return Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
  }

  fun readTextCapped(file: File, maxBytes: Long): String {
    if (!file.isFile) return ""
    val bytes = file.readBytes()
    val limited = if (bytes.size.toLong() <= maxBytes) bytes else bytes.copyOf(maxBytes.toInt())
    val text = String(limited, Charsets.UTF_8)
    return if (bytes.size.toLong() > maxBytes) "$text\n…(truncated)" else text
  }

  fun humanSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
  }

  fun iconFor(attachment: ChatAttachment): String = when (attachment.kind) {
    ChatAttachment.Kind.IMAGE -> "🖼"
    ChatAttachment.Kind.TEXT -> "📄"
    ChatAttachment.Kind.AUDIO -> "🎵"
    ChatAttachment.Kind.VIDEO -> "🎬"
    ChatAttachment.Kind.ARCHIVE -> "🗜"
    ChatAttachment.Kind.FILE -> "📎"
  }

  /**
   * The host directory that backs the ACP cwd, when it is the local Debian
   * project bind (`filesDir/projects` -> `/root/project`). Returns null for
   * relay/Termux workspaces the app cannot write into.
   */
  fun workspaceHostDir(context: Context, cwd: String, localDebian: Boolean): File? {
    if (!localDebian) return null
    if (cwd != "/root/project" && !cwd.startsWith("/root/project/")) return null
    return runCatching {
      val projectsRoot = File(context.filesDir, "projects").canonicalFile
      val relative = cwd.removePrefix("/root/project").trimStart('/')
      val workspace = File(projectsRoot, relative).canonicalFile
      if (workspace == projectsRoot || workspace.path.startsWith(projectsRoot.path + File.separator)) {
        if (!workspace.exists()) workspace.mkdirs()
        if (workspace.isDirectory) workspace else null
      } else {
        null
      }
    }.getOrNull()
  }

  /** Copy a file into `<workspace>/attachments/` and return its relative path. */
  fun copyIntoWorkspace(attachment: ChatAttachment, workspace: File): String {
    val source = File(attachment.localPath)
    if (!source.isFile) throw IOException("${attachment.name} is no longer available")
    if (source.length() > MAX_FILE_BYTES) throw IOException("${attachment.name} exceeds the 20 MB limit")
    if (!workspace.isDirectory) throw IOException("the active project workspace is unavailable")

    val root = workspace.canonicalFile
    val dir = File(root, "attachments").apply { if (!exists()) mkdirs() }.canonicalFile
    if (dir != root && !dir.path.startsWith(root.path + File.separator)) {
      throw IOException("attachments folder escaped the project root")
    }

    val base = safeName(attachment.name)
    val dot = base.lastIndexOf('.')
    val stem = if (dot > 0) base.substring(0, dot) else base
    val ext = if (dot > 0) base.substring(dot) else ""

    var target: File? = null
    for (i in 0 until 200) {
      val suffix = if (i == 0) "" else "_${System.currentTimeMillis()}_$i"
      val candidate = File(dir, "$stem$suffix$ext")
      if (!candidate.exists()) { target = candidate; break }
    }
    val dest = target ?: throw IOException("could not allocate a unique attachment name")

    val temp = File.createTempFile(".ag-attach-", ".tmp", dir)
    var moved = false
    try {
      source.inputStream().use { ins ->
        FileOutputStream(temp).use { out ->
          val buffer = ByteArray(32 * 1024)
          var n: Int
          while (ins.read(buffer).also { n = it } > 0) out.write(buffer, 0, n)
        }
      }
      if (!temp.renameTo(dest)) throw IOException("could not commit attachment into the project")
      moved = true
      return "attachments/${dest.name}"
    } finally {
      if (!moved) temp.delete()
    }
  }

  fun safeName(name: String): String {
    var value = name.trim()
    val slash = maxOf(value.lastIndexOf('/'), value.lastIndexOf('\\'))
    if (slash >= 0) value = value.substring(slash + 1)
    value = value.replace(Regex("[^A-Za-z0-9._-]"), "_")
    while (value.startsWith(".")) value = value.substring(1)
    if (value.isEmpty()) value = "attachment"
    if (value.length > 100) {
      val dot = value.lastIndexOf('.')
      val ext = if (dot > 0 && value.length - dot <= 12) value.substring(dot) else ""
      value = value.substring(0, minOf(88, value.length - ext.length)) + ext
    }
    return value
  }

  private fun attachmentDir(context: Context): File =
    File(context.filesDir, "chat_attachments").apply { mkdirs() }

  private fun queryName(context: Context, uri: Uri): String {
    var name = "attachment"
    runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
        if (cur.moveToFirst()) {
          val ix = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (ix >= 0) cur.getString(ix)?.takeIf { it.isNotBlank() }?.let { name = it }
        }
      }
    }
    if (name == "attachment") {
      uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { name = it }
    }
    return name
  }

  private fun downscaleImage(context: Context, uri: Uri): File {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("not a decodable image")

    var sample = 1
    while (bounds.outWidth / (sample * 2) >= MAX_IMAGE_EDGE || bounds.outHeight / (sample * 2) >= MAX_IMAGE_EDGE) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
      ?: throw IOException("image decode failed")

    val w = bitmap.width
    val h = bitmap.height
    val scale = minOf(1f, MAX_IMAGE_EDGE.toFloat() / maxOf(w, h).toFloat())
    if (scale < 1f) {
      val scaled = Bitmap.createScaledBitmap(
        bitmap,
        maxOf(1, Math.round(w * scale)),
        maxOf(1, Math.round(h * scale)),
        true
      )
      if (scaled !== bitmap) bitmap.recycle()
      bitmap = scaled
    }

    val out = File(attachmentDir(context), "img_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg")
    FileOutputStream(out).use { fos -> bitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_QUALITY, fos) }
    bitmap.recycle()
    return out
  }

  private fun imageDimensions(file: File): Pair<Int, Int> {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    return maxOf(1, opts.outWidth) to maxOf(1, opts.outHeight)
  }

  private fun withImageExtension(name: String): String {
    val lower = name.lowercase(Locale.ROOT)
    return if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) name else name.substringBeforeLast('.', name) + ".jpg"
  }

  private fun extensionFor(name: String, mime: String): String {
    val dot = name.lastIndexOf('.')
    if (dot >= 0 && dot < name.length - 1) {
      val ext = name.substring(dot).replace(Regex("[^A-Za-z0-9.]"), "")
      if (ext.length in 2..11) return ext
    }
    val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    return if (!fromMime.isNullOrBlank()) ".$fromMime" else ".bin"
  }

  private fun kindFor(mime: String, name: String): ChatAttachment.Kind {
    val m = mime.lowercase(Locale.ROOT)
    return when {
      m.startsWith("image/") -> ChatAttachment.Kind.IMAGE
      m.startsWith("text/") -> ChatAttachment.Kind.TEXT
      m.startsWith("audio/") -> ChatAttachment.Kind.AUDIO
      m.startsWith("video/") -> ChatAttachment.Kind.VIDEO
      m.contains("json") || m.contains("xml") || m.contains("javascript") ||
        m.contains("yaml") || m.contains("x-sh") || m.contains("x-httpd-php") ||
        m.contains("x-python") || m.contains("csv") || m.contains("sql") -> ChatAttachment.Kind.TEXT
      m.contains("zip") || m.contains("tar") || m.contains("gzip") || m.contains("7z") ||
        m.contains("rar") || m.contains("x-bzip") || m.contains("x-xz") -> ChatAttachment.Kind.ARCHIVE
      else -> {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isNotEmpty() && ext in TEXT_EXTENSIONS) ChatAttachment.Kind.TEXT else ChatAttachment.Kind.FILE
      }
    }
  }
}
