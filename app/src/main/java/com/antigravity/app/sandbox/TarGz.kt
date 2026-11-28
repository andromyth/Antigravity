package com.antigravity.app.sandbox

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.ArrayDeque
import java.util.zip.GZIPInputStream

object TarGz {
  fun interface LinkHandler {
    fun link(destDir: File, name: String, target: String, exec: Boolean)
  }

  fun extractAll(raw: InputStream, destDir: File, gz: Boolean, progress: (String) -> Unit) {
    extractAll(raw, destDir, gz, progress, null)
  }

  fun extractAll(
    raw: InputStream,
    destDir: File,
    gz: Boolean,
    progress: (String) -> Unit,
    handler: LinkHandler?
  ) {
    val inStream = if (gz) GZIPInputStream(BufferedInputStream(raw, 1 shl 16)) else BufferedInputStream(raw, 1 shl 16)
    val links = ArrayList<Link>()
    val execFiles = ArrayList<String>()
    var files = 0
    val hdr = ByteArray(512)
    var pendingLinkTarget: String? = null

    try {
      while (readFully(inStream, hdr)) {
        if (isZero(hdr)) break
        var type = hdr[156].toInt() and 0xFF
        var size = parseSize(hdr, 124, 12)
        var name = norm(cstr(hdr, 0, 100))
        val mode = parseSize(hdr, 100, 8).toInt()
        var regular = type == '0'.code || type == 0

        if (type == 'K'.code) {
          if (size in 1..65536) {
            val lb = ByteArray(size.toInt())
            if (!readFully(inStream, lb)) break
            pendingLinkTarget = cstr(lb, 0, lb.size)
          }
          skipPad(inStream, size)
          continue
        }
        if (type == 'L'.code) {
          if (size < 1 || size > 65536) throw IOException("bad longname size $size")
          val nb = ByteArray(size.toInt())
          if (!readFully(inStream, nb)) break
          name = norm(cstr(nb, 0, nb.size))
          skipPad(inStream, size)
          if (!readFully(inStream, hdr) || isZero(hdr)) break
          type = hdr[156].toInt() and 0xFF
          size = parseSize(hdr, 124, 12)
          regular = type == '0'.code || type == 0
        } else if (type == 'x'.code) {
          if (size in 1..(1 shl 20)) {
            val pb = ByteArray(size.toInt())
            if (!readFully(inStream, pb)) break
            val path = paxField(pb, "path")
            val lp = paxField(pb, "linkpath")
            if (lp != null) pendingLinkTarget = lp
            skipPad(inStream, size)
            if (!readFully(inStream, hdr) || isZero(hdr)) break
            type = hdr[156].toInt() and 0xFF
            size = parseSize(hdr, 124, 12)
            if (path != null) name = norm(path)
            regular = type == '0'.code || type == 0
          } else {
            skipFully(inStream, size)
            skipPad(inStream, size)
            continue
          }
        } else if (hdr[257] == 'u'.code.toByte() && hdr[262] == 0.toByte() && hdr[263] == '0'.code.toByte()) {
          val prefix = norm(cstr(hdr, 345, 155))
          if (prefix.isNotEmpty() && name.isNotEmpty()) name = "$prefix/$name"
        }

        if (name.isEmpty() || name == ".") {
          skipFully(inStream, size)
          skipPad(inStream, size)
          continue
        }

        if (regular) {
          val out = File(destDir, name)
          out.parentFile?.mkdirs()
          FileOutputStream(out).use { o -> copyN(inStream, o, size) }
          files++
          if (mode and 0x1FF != 0) execFiles.add(name)
        } else if (type == '5'.code) {
          File(destDir, name).mkdirs()
        } else if (type == '2'.code) {
          val target = pendingLinkTarget ?: cstr(hdr, 157, 100)
          pendingLinkTarget = null
          links.add(Link(name, target))
        } else if (type == '1'.code && handler != null) {
          var target = pendingLinkTarget ?: cstr(hdr, 157, 100)
          pendingLinkTarget = null
          if (!target.startsWith("/")) target = "/$target"
          handler.link(destDir, name, target, mode and 0x1FF != 0)
        } else if (type != 'x'.code && type != 'K'.code && type != 'L'.code) {
          pendingLinkTarget = null
        }
        skipPad(inStream, size)
      }
    } finally {
      try { inStream.close() } catch (_: IOException) {}
    }

    progress("resolving ${links.size} symlinks...")

    if (handler != null) {
      var made = 0
      for (l in links) {
        if (made++ % 60 == 0) progress("linking... $made/${links.size}")
        handler.link(destDir, l.name, l.target, false)
      }
      finish(destDir, links, execFiles, progress, files)
      return
    }

    copyWithin(destDir, "bin/busybox", "bin/sh")
    copyWithin(destDir, "bin/busybox", "bin/ash")

    var made = 0
    for (l in links) {
      if (made++ % 40 == 0) progress("resolving symlinks... $made/${links.size}")
      resolveLink(destDir, l.name, l.target)
    }
    finish(destDir, links, execFiles, progress, files)
  }

  private data class Link(val name: String, val target: String)

  private fun finish(destDir: File, links: List<Link>, execFiles: List<String>, progress: (String) -> Unit, files: Int) {
    for (e in execFiles) File(destDir, e).setExecutable(true, false)
    for (l in links) {
      val f = File(destDir, l.name)
      if (f.exists() && f.isFile) f.setExecutable(true, false)
    }
    progress("extracted $files files, ${links.size} links")
  }

  private fun paxField(rec: ByteArray, key: String): String? {
    val s = String(rec)
    var pos = 0
    while (pos < s.length) {
      var nl = s.indexOf('\n', pos)
      if (nl < 0) nl = s.length
      val r = s.substring(pos, nl)
      pos = nl + 1
      val sp = r.indexOf(' ')
      val eq = if (sp >= 0) r.indexOf('=', sp + 1) else -1
      if (sp <= 0 || eq < 0) continue
      if (r.substring(sp + 1, eq) == key) return r.substring(eq + 1)
    }
    return null
  }

  private fun resolveLink(destDir: File, name: String, target: String) {
    try {
      if (target == "/bin/busybox") {
        writeShim(destDir, name, File(name).name)
        return
      }
      val resolved = if (target.startsWith("/")) norm(target.substring(1)) else norm(rel(name, target))
      val src = File(destDir, resolved)
      if (src.isDirectory) {
        File(destDir, name).mkdirs()
      } else if (src.isFile && src.length() <= 12L * 1024 * 1024) {
        val dst = File(destDir, name)
        dst.parentFile?.mkdirs()
        FileInputStream(src).use { input ->
          FileOutputStream(dst).use { output ->
            val b = ByteArray(1 shl 16)
            var n: Int
            while (input.read(b).also { n = it } > 0) output.write(b, 0, n)
          }
        }
        dst.setExecutable(true, false)
      }
    } catch (_: Exception) {}
  }

  private fun writeShim(destDir: File, name: String, applet: String) {
    try {
      val f = File(destDir, name)
      f.parentFile?.mkdirs()
      FileOutputStream(f).use { o ->
        o.write("#!/bin/sh\nexec /bin/busybox $applet \"$@\"\n".toByteArray(Charsets.UTF_8))
      }
    } catch (_: Exception) {}
  }

  private fun copyWithin(destDir: File, from: String, to: String) {
    try {
      val src = File(destDir, from)
      val dst = File(destDir, to)
      dst.parentFile?.mkdirs()
      FileInputStream(src).use { input ->
        FileOutputStream(dst).use { output ->
          val b = ByteArray(1 shl 16)
          var n: Int
          while (input.read(b).also { n = it } > 0) output.write(b, 0, n)
        }
      }
      dst.setExecutable(true, false)
    } catch (_: Exception) {}
  }

  fun rel(name: String, target: String): String {
    val slash = name.lastIndexOf('/')
    val dir = if (slash >= 0) name.substring(0, slash + 1) else ""
    return dir + target
  }

  fun norm(p: String?): String {
    if (p == null) return ""
    val parts = p.split("/")
    val st = ArrayDeque<String>()
    for (s in parts) {
      if (s.isEmpty() || s == ".") continue
      if (s == "..") {
        if (st.isNotEmpty()) st.removeLast()
        continue
      }
      st.addLast(s)
    }
    return st.joinToString("/")
  }

  private fun isZero(b: ByteArray): Boolean {
    for (k in 0 until 512) if (b[k] != 0.toByte()) return false
    return true
  }

  private fun readFully(input: InputStream, b: ByteArray): Boolean {
    var got = 0
    while (got < b.size) {
      val n = input.read(b, got, b.size - got)
      if (n == -1) break
      got += n
    }
    return got == b.size
  }

  fun parseSize(b: ByteArray, off: Int, len: Int): Long {
    if (b[off].toInt() and 0x80 != 0) {
      var v = (b[off].toInt() and 0x7F).toLong()
      for (k in 1 until len) v = (v shl 8) or (b[off + k].toLong() and 0xFF)
      return v
    }
    var v = 0L
    for (k in 0 until len) {
      val c = b[off + k].toInt()
      if (c == 0 || c == ' '.code) {
        if (v > 0) break
        continue
      }
      if (c < '0'.code || c > '7'.code) break
      v = (v shl 3) or (c - '0'.code).toLong()
    }
    return v
  }

  private fun cstr(b: ByteArray, off: Int, maxLen: Int): String {
    var end = off
    val stop = off + maxLen
    while (end < stop && b[end] != 0.toByte()) end++
    return String(b, off, end - off)
  }

  private fun skipPad(input: InputStream, size: Long) {
    val pad = (512 - (size % 512)) % 512
    if (pad > 0) skipFully(input, pad)
  }

  private fun skipFully(input: InputStream, n: Long) {
    var left = n
    while (left > 0) {
      val s = input.skip(left)
      if (s <= 0) {
        if (input.read() == -1) return
        left -= 1
      } else {
        left -= s
      }
    }
  }

  private fun copyN(input: InputStream, output: FileOutputStream, n: Long) {
    val b = ByteArray(1 shl 16)
    var left = n
    while (left > 0) {
      val want = minOf(b.size.toLong(), left).toInt()
      val got = input.read(b, 0, want)
      if (got == -1) throw IOException("unexpected EOF in entry data")
      output.write(b, 0, got)
      left -= got
    }
  }
}
