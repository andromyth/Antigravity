package com.antigravity.app.data

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.utils.IOUtils
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class ArtifactManager(private val context: Context) {
  val artifactsDir = File(context.cacheDir, "artifacts")

  suspend fun download(envId: String, api: InteractionsApi): File {
    artifactsDir.mkdirs()
    val dest = File(artifactsDir, "environment-$envId.tar")
    api.downloadEnvironment(envId, dest)
    return dest
  }

  suspend fun extract(tar: File, envId: String): List<File> {
    val dest = File(artifactsDir, "extracted-$envId")
    dest.mkdirs()
    val out = mutableListOf<File>()
    TarArchiveInputStream(BufferedInputStream(tar.inputStream())).use { tis ->
      var entry = tis.nextTarEntry
      while (entry != null) {
        if (!entry.isDirectory) {
          val name = entry.name
          val target = File(dest, name)
          // path traversal guard
          val canonDest = dest.canonicalPath
          val canonTarget = target.canonicalPath
          if (!canonTarget.startsWith(canonDest + File.separator) && canonTarget != canonDest) {
            entry = tis.nextTarEntry; continue
          }
          target.parentFile.mkdirs()
          target.outputStream().use { fos -> IOUtils.copy(tis, fos) }
          out += target
        }
        entry = tis.nextTarEntry
      }
    }
    return out
  }

  fun listExtracted(envId: String): List<File> {
    val dest = File(artifactsDir, "extracted-$envId")
    return if (dest.exists()) dest.walkTopDown().filter { it.isFile }.toList() else emptyList()
  }

  fun mimeType(file: File): String? =
    java.net.URLConnection.guessContentTypeFromName(file.name)
}
