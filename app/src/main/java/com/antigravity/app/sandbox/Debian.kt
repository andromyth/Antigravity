package com.antigravity.app.sandbox

import android.content.Context
import android.system.Os
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object Debian {
  const val TAG_VER = "bookworm"
  private const val REG_AUTH =
    "https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/debian:pull"
  private const val REG = "https://registry-1.docker.io/v2/library/debian/"
  private const val AGY_MANIFEST =
    "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/linux_arm64.json"

  @Volatile private var installing = false

  fun dir(c: Context): File = File(c.filesDir, "debian")
  fun rootfsDir(c: Context): File = File(dir(c), "rootfs")
  fun nativeLibDir(c: Context): File = File(c.applicationInfo.nativeLibraryDir)
  fun libDir(c: Context): File = File(dir(c), "lib")
  fun prootPath(c: Context): File = File(nativeLibDir(c), "libproot.so")
  fun loaderPath(c: Context): File = File(nativeLibDir(c), "libloader.so")
  fun shmemPath(c: Context): File = File(nativeLibDir(c), "libandroid-shmem.so")
  fun tallocPath(c: Context): File = File(nativeLibDir(c), "libtalloc.so")
  fun agyPath(c: Context): File = File(rootfsDir(c), "usr/local/bin/agy")
  fun agyReady(c: Context): Boolean = agyPath(c).isFile && agyPath(c).canExecute()
  fun agyVersion(c: Context): String? =
    runCatching { File(dir(c), ".agy-version").takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null } }.getOrNull()

  private const val OPENCODE_PAYLOAD_URL =
    "https://github.com/andromyth/andromyth-opencode-android-secure/releases/download/standalone-payload-v1/oc_pkg.bin"
  private const val OPENCODE_PAYLOAD_SHA256 =
    "6384e745af0ee988a6f51e8aa205c0d71b614e0bb100d22c4e535b355d673a7d"

  fun opencodeDir(c: Context): File = File(c.filesDir, "opencode")
  fun opencodeHomeDir(c: Context): File = File(opencodeDir(c), "home")
  fun opencodePath(c: Context): File = File(opencodeDir(c), "bin/opencode")
  fun opencodeReady(c: Context): Boolean {
    val bin = opencodePath(c)
    return bin.isFile && bin.canExecute() && isElf(bin)
  }
  fun opencodeVersion(c: Context): String? =
    runCatching { File(opencodeDir(c), ".opencode-version").takeIf { it.isFile }?.readText()?.trim()?.ifBlank { null } }.getOrNull()

  fun ensureOpencodeDirs(c: Context) {
    val base = opencodeDir(c)
    val home = opencodeHomeDir(c)
    listOf(
      base,
      File(base, "bin"),
      File(base, "tmp"),
      home,
      File(home, ".local/share/opencode"),
      File(home, ".config/opencode"),
      File(home, ".cache"),
      File(home, ".local/state"),
      File(c.filesDir, "projects")
    ).forEach { runCatching { it.mkdirs() } }
  }

  fun hostWorkspacePath(c: Context, cwd: String): String {
    val projectsRoot = File(c.filesDir, "projects").apply { mkdirs() }.canonicalFile
    val normalized = cwd.trim()
    val target = when {
      normalized.isBlank() || normalized == "/root/project" -> projectsRoot
      normalized.startsWith("/root/project/") -> {
        val rel = normalized.removePrefix("/root/project/").trimStart('/')
        File(projectsRoot, rel).canonicalFile
      }
      else -> File(normalized).canonicalFile
    }
    if (normalized == "/root/project" || normalized.startsWith("/root/project/")) {
      if (target != projectsRoot && !target.path.startsWith(projectsRoot.path + File.separator)) {
        return projectsRoot.absolutePath
      }
    }
    runCatching { target.mkdirs() }
    return target.absolutePath
  }

  private fun ensureOpencodeCaBundle(c: Context): String? {
    return try {
      val sslDir = File(opencodeHomeDir(c), "etc/ssl")
      sslDir.mkdirs()
      val out = File(sslDir, "ca-bundle.pem")
      val parts = LinkedHashSet<String>()
      var count = 0
      val sysDir = File("/system/etc/security/cacerts")
      sysDir.listFiles()?.sortedBy { it.name }?.forEach { f ->
        if (f.isFile) {
          val text = runCatching { f.readText(Charsets.UTF_8) }.getOrNull()?.trim()
          if (!text.isNullOrEmpty()) {
            count++
            parts.add(text)
          }
        }
      }
      val debianCa = File(rootfsDir(c), "etc/ssl/certs/ca-certificates.crt")
      if (debianCa.isFile) {
        val text = runCatching { debianCa.readText(Charsets.UTF_8) }.getOrNull()?.trim()
        if (!text.isNullOrEmpty()) {
          count++
          parts.add(text)
        }
      }
      if (count == 0 || parts.isEmpty()) return null
      val merged = parts.joinToString("\n") + "\n"
      val marker = File(sslDir, ".bundle-id")
      val id = "$count:${merged.length}"
      if (!out.isFile || !marker.isFile || runCatching { marker.readText().trim() }.getOrNull() != id) {
        writeText(out, merged)
        writeText(marker, id)
      }
      out.absolutePath
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Builds a process for the standalone native Android ARM64 OpenCode binary
   * (`standalone-payload-v1`). On Android 10+ (targetSdk 29+), SELinux denies
   * direct `execute_no_trans` on `app_data_file` — so we launch the Bionic
   * binary through the bundled `libproot.so` + `libloader.so` trampoline from
   * `nativeLibraryDir` (no Debian rootfs required; host filesystem & netd DNS
   * are used directly).
   */
  fun opencodeProcess(c: Context, args: List<String>, cwd: String): ProcessBuilder {
    ensureOpencodeDirs(c)
    ensureDirs(c)
    unpackBinaries(c)
    val hostDir = File(hostWorkspacePath(c, cwd)).apply { mkdirs() }
    val home = opencodeHomeDir(c).absolutePath
    val argv = ArrayList<String>()
    argv.add(prootPath(c).absolutePath)
    argv.add("--kill-on-exit")
    argv.add("--cwd=${hostDir.absolutePath}")
    argv.addAll(args)
    val pb = ProcessBuilder(argv)
    pb.directory(hostDir)
    pb.redirectErrorStream(true)
    val e = pb.environment()
    e["PROOT_LOADER"] = loaderPath(c).absolutePath
    e["PROOT_TMP_DIR"] = File(dir(c), "tmp").apply { mkdirs() }.absolutePath
    e["LD_LIBRARY_PATH"] = ldLibraryPath(c)
    e["PROOT_IGNORE_MISSING_BINDINGS"] = "1"
    if (useNoSeccomp(c)) e["PROOT_NO_SECCOMP"] = "1" else e.remove("PROOT_NO_SECCOMP")
    val pp = ProxyServer.ensureStarted(c)
    if (pp > 0) {
      val px = "http://127.0.0.1:$pp"
      e["http_proxy"] = px
      e["https_proxy"] = px
      e["HTTP_PROXY"] = px
      e["HTTPS_PROXY"] = px
      val no = "127.0.0.1,localhost,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16"
      e["no_proxy"] = no
      e["NO_PROXY"] = no
    }
    e["HOME"] = home
    e["XDG_DATA_HOME"] = "$home/.local/share"
    e["XDG_CONFIG_HOME"] = "$home/.config"
    e["XDG_CACHE_HOME"] = "$home/.cache"
    e["XDG_STATE_HOME"] = "$home/.local/state"
    e["TMPDIR"] = File(opencodeDir(c), "tmp").absolutePath
    e["PATH"] = "/system/bin:/system/xbin:${File(opencodeDir(c), "bin").absolutePath}:${homeDir(c).absolutePath}"
    e["TERM"] = "xterm-256color"
    e.remove("LD_PRELOAD")
    e.remove("PREFIX")
    e.remove("TERMUX_VERSION")
    val ca = ensureOpencodeCaBundle(c)
    if (ca != null) {
      e["SSL_CERT_FILE"] = ca
      e["CURL_CA_BUNDLE"] = ca
      e["GIT_SSL_CAINFO"] = ca
      e["REQUESTS_CA_BUNDLE"] = ca
      e["PIP_CERT"] = ca
      e["NODE_EXTRA_CA_CERTS"] = ca
      e["NPM_CONFIG_CAFILE"] = ca
    }
    val gh = c.getSharedPreferences("github_settings", Context.MODE_PRIVATE)
      .getString("pat", null)
    if (!gh.isNullOrBlank()) {
      val token = gh.trim()
      e["GH_TOKEN"] = token
      val basic = Base64.encodeToString(
        "x-access-token:$token".toByteArray(Charsets.UTF_8),
        Base64.NO_WRAP
      )
      e["GIT_CONFIG_COUNT"] = "1"
      e["GIT_CONFIG_KEY_0"] = "http.https://github.com/.extraheader"
      e["GIT_CONFIG_VALUE_0"] = "AUTHORIZATION: basic $basic"
    }
    return pb
  }

  /**
   * Downloads and installs the native Android ARM64 standalone OpenCode binary
   * (`standalone-payload-v1/oc_pkg.bin`, ~57 MiB compressed). Speaks ACP
   * natively (`opencode acp`) and runs directly on Android without proot.
   */
  fun ensureOpencode(c: Context, progress: (String) -> Unit): Boolean {
    ensureOpencodeDirs(c)
    if (opencodeReady(c)) {
      say(progress, "OpenCode ${opencodeVersion(c) ?: "engine"} ready")
      return true
    }
    val archive = File(c.cacheDir, "oc_pkg.bin")
    val stage = File(c.cacheDir, "opencode-stage")
    return try {
      say(progress, "downloading standalone OpenCode engine (~57 MB, one-time)...")
      downloadUrl(OPENCODE_PAYLOAD_URL, archive, progress, "OpenCode engine")
      val actualSha = sha256(archive)
      if (!actualSha.equals(OPENCODE_PAYLOAD_SHA256, ignoreCase = true)) {
        archive.delete()
        say(progress, "OpenCode checksum mismatch (got $actualSha)")
        return false
      }
      if (stage.exists()) stage.deleteRecursively()
      stage.mkdirs()
      say(progress, "extracting standalone OpenCode engine...")
      FileInputStream(archive).use { TarGz.extractAll(it, stage, true, progress) }
      val binary = stage.walkTopDown().firstOrNull { it.isFile && it.name == "opencode" }
      if (binary == null || !isElf(binary)) {
        say(progress, "OpenCode payload did not contain a valid ELF binary")
        return false
      }
      val dst = opencodePath(c)
      dst.parentFile?.mkdirs()
      if (dst.exists()) dst.delete()
      if (!binary.renameTo(dst)) {
        FileInputStream(binary).use { input ->
          FileOutputStream(dst).use { output -> input.copyTo(output, 1 shl 16) }
        }
      }
      makeExec(dst)
      archive.delete()
      stage.deleteRecursively()
      val out = StringBuilder()
      var p: Process? = null
      val rc = try {
        p = opencodeProcess(c, listOf(dst.absolutePath, "--version"), hostWorkspacePath(c, "/root/project")).start()
        val finished = p.waitFor(20, TimeUnit.SECONDS)
        if (!finished) {
          p.destroyForcibly()
          -1
        } else {
          out.append(readAll(p.inputStream))
          p.exitValue()
        }
      } catch (e: Exception) {
        out.append(e.toString())
        -1
      } finally {
        if (p != null && p.isAlive) runCatching { p.destroyForcibly() }
      }
      if (rc != 0 || !opencodeReady(c)) {
        say(progress, "OpenCode verification failed (rc=$rc): ${out.toString().takeLast(400)}")
        return false
      }
      val version = out.lineSequence()
        .map { it.trim() }
        .lastOrNull { it.isNotEmpty() && !it.contains(' ') && it.first().isDigit() }
        ?: "installed"
      writeMarker(File(opencodeDir(c), ".opencode-version"), "$version\n")
      say(progress, "OpenCode $version installed")
      true
    } catch (e: Exception) {
      say(progress, "OpenCode install failed: ${e.message ?: e.javaClass.simpleName}")
      runCatching { archive.delete() }
      runCatching { stage.deleteRecursively() }
      false
    }
  }

  /**
   * Writes OpenCode configuration in its app-private HOME. When an OpenRouter
   * API key is provided, it is saved to auth.json and OpenRouter models are
   * available alongside OpenCode's built-in models. When blank, OpenCode runs
   * standalone with its own default/free models and no OpenRouter key required.
   */
  fun writeOpencodeConfig(c: Context, openRouterKey: String, model: String? = null): Boolean {
    return try {
      ensureOpencodeDirs(c)
      val authDir = File(opencodeHomeDir(c), ".local/share/opencode")
      val cfgDir = File(opencodeHomeDir(c), ".config/opencode")
      authDir.mkdirs()
      cfgDir.mkdirs()
      val authFile = File(authDir, "auth.json")
      val cfgFile = File(cfgDir, "opencode.json")
      val cfg = runCatching { JSONObject(cfgFile.readText()) }.getOrDefault(JSONObject())
      cfg.put("\$schema", "https://opencode.ai/config.json")
      cfg.put("autoupdate", false)

      val key = openRouterKey.trim()
      if (key.isNotEmpty()) {
        val auth = runCatching { JSONObject(authFile.readText()) }.getOrDefault(JSONObject())
        auth.put("openrouter", JSONObject().put("type", "api").put("key", key))
        authFile.writeText(auth.toString(2), Charsets.UTF_8)
        val trimmedModel = model?.trim().orEmpty()
        if (trimmedModel.isNotEmpty() && !trimmedModel.startsWith("opencode/")) {
          val id = trimmedModel.removePrefix("openrouter/")
          cfg.put("model", "openrouter/$id")
        }
      } else {
        if (cfg.optString("model", "").startsWith("openrouter/")) {
          cfg.remove("model")
        }
        if (authFile.isFile) {
          val auth = runCatching { JSONObject(authFile.readText()) }.getOrNull()
          if (auth != null && auth.has("openrouter")) {
            auth.remove("openrouter")
            authFile.writeText(auth.toString(2), Charsets.UTF_8)
          }
        }
      }
      cfgFile.writeText(cfg.toString(2), Charsets.UTF_8)
      true
    } catch (e: Exception) {
      android.util.Log.w("antigravity-debian", "writeOpencodeConfig failed: ${e.message}")
      false
    }
  }
  fun homeDir(c: Context): File {
    val f = File(c.filesDir, "home")
    if (!f.exists()) f.mkdirs()
    return f
  }

  fun extracted(c: Context): Boolean =
    File(dir(c), ".extracted").exists() && File(rootfsDir(c), "bin/bash").exists()

  fun probeOk(c: Context): Boolean = File(dir(c), ".probe").exists()

  private fun noSeccompMarker(c: Context): File = File(dir(c), ".no-seccomp")

  fun useNoSeccomp(c: Context): Boolean = noSeccompMarker(c).isFile

  private fun needsNoSeccompFallback(rc: Int, output: String): Boolean =
    rc == 159 ||
      output.contains("PROOT_NO_SECCOMP", ignoreCase = true) ||
      output.contains("1202161") ||
      output.contains("Operation not permitted", ignoreCase = true)

  fun aptReady(c: Context): Boolean {
    val root = rootfsDir(c)
    return File(dir(c), ".apt-ready").isFile &&
      File(root, "usr/bin/git").isFile &&
      File(root, "usr/bin/perl").isFile &&
      File(root, "usr/share/debconf/frontend").isFile &&
      File(root, "usr/sbin/dpkg-preconfigure").isFile &&
      File(root, "etc/ssl/certs/ca-certificates.crt").isFile
  }

  fun active(c: Context): Boolean =
    extracted(c) && probeOk(c) && prefs(c).getBoolean("debian_shell", true)

  fun status(c: Context): String {
    if (!extracted(c)) return "not installed"
    if (!probeOk(c)) {
      val rep = File(dir(c), "probe-report.txt").exists()
      return "installed · proot probe failed — Debian shell inactive" + if (rep) " · report saved" else ""
    }
    if (!aptReady(c)) return "Debian installed · apt/git bootstrap incomplete"
    val agyInfo = if (agyReady(c)) " · agy ${agyVersion(c) ?: "ready"}" else ""
    return if (prefs(c).getBoolean("debian_shell", true)) "active · Debian 12 + apt + git$agyInfo" else "installed · switched off$agyInfo"
  }

  fun sizeOf(c: Context): Long = sizeOf(dir(c))

  private fun prefs(c: Context) = c.getSharedPreferences("antigravity_settings", Context.MODE_PRIVATE)

  fun ensureDirs(c: Context) {
    try {
      dir(c).mkdirs()
      File(dir(c), "tmp").mkdirs()
      File(c.filesDir, "projects").mkdirs()
      homeDir(c)
      if (extracted(c)) File(rootfsDir(c), "tmp").mkdirs()
    } catch (_: Exception) {}
  }

  fun agySettingsFile(c: Context): File =
    File(rootfsDir(c), "root/.gemini/antigravity-cli/settings.json")

  fun ensureAgySettings(c: Context) {
    if (!rootfsDir(c).isDirectory) return
    try {
      val f = agySettingsFile(c)
      f.parentFile?.mkdirs()
      val obj = if (f.isFile) {
        runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
      } else {
        JSONObject()
      }
      obj.put("enableTerminalSandbox", false)
      obj.put("agentMode", "accept-edits")
      f.writeText(obj.toString(2), Charsets.UTF_8)
    } catch (_: Exception) {}
  }

  fun install(c: Context, progress: (String) -> Unit): Boolean {
    ensureDirs(c)
    synchronized(this) {
      if (installing) return false
      installing = true
    }
    try {
      say(progress, "checking native proot toolkit...")
      unpackBinaries(c)

      if (!preflightProot(c, progress)) {
        say(progress, "proot host preflight failed — Debian download skipped")
        return false
      }

      if (!extracted(c)) {
        val blob = File(c.cacheDir, "debian-rootfs.tar.gz")
        if (!blob.exists() || blob.length() < 30_000_000) {
          say(progress, "resolving debian:bookworm arm64 image...")
          val digest = resolveLayer()
          say(progress, "downloading Debian 12 rootfs (~48 MB)...")
          downloadBlob(digest, blob, progress)
        }
        say(progress, "extracting Debian rootfs (~150 MB, one-time)...")
        extract(c, blob, progress)
        blob.delete()
        say(progress, "configuring apt + DNS bridge...")
        configure(c)
        writeMarker(File(dir(c), ".extracted"), "ok\n")
      } else {
        ensureDirs(c)
      }

      say(progress, "probing proot on this device...")
      if (!probe(c, progress)) {
        say(progress, "proot probe failed — Debian shell inactive")
        return false
      }

      if (!aptReady(c)) {
        say(progress, "bootstrapping apt + git...")
        if (!aptBootstrap(c, progress)) return false
      }

      try {
        installAgy(c, progress)
      } catch (e: Exception) {
        say(progress, "agent engine install deferred: $e")
      }

      say(progress, "Debian ready — apt and git verified")
      return true
    } catch (e: Exception) {
      say(progress, "Debian install failed: $e")
      return false
    } finally {
      installing = false
    }
  }

  private fun say(progress: (String) -> Unit, s: String) {
    android.util.Log.i("antigravity-debian", s)
    try { progress(s) } catch (_: Exception) {}
  }

  private fun unpackBinaries(c: Context) {
    val n = nativeLibDir(c)
    val missing = listOf("libproot.so", "libloader.so", "libandroid-shmem.so", "libtalloc.so")
      .filterNot { File(n, it).isFile }
    if (missing.isNotEmpty()) {
      throw IOException("native proot toolkit missing from ${n.absolutePath}: ${missing.joinToString()}")
    }
    for (f in listOf(prootPath(c), loaderPath(c), shmemPath(c), tallocPath(c))) {
      if (!f.canExecute()) f.setExecutable(true, false)
    }
    val lib = libDir(c)
    lib.mkdirs()
    val link = File(lib, "libtalloc.so.2")
    try { Os.remove(link.absolutePath) } catch (_: Exception) {}
    try {
      Os.symlink(tallocPath(c).absolutePath, link.absolutePath)
    } catch (e: Exception) {
      throw IOException("cannot link libtalloc.so.2: $e")
    }
  }

  private fun ldLibraryPath(c: Context): String =
    "${nativeLibDir(c).absolutePath}:${libDir(c).absolutePath}"

  private data class PreflightResult(
    val rc: Int,
    val output: String,
    val timedOut: Boolean,
    val argv: List<String>,
    val error: Exception? = null
  )

  private fun runPreflightAttempt(
    c: Context,
    noSeccomp: Boolean,
    verbose: Boolean = false,
    targetCmd: List<String> = listOf("/system/bin/echo", "probe-ok")
  ): PreflightResult {
    var p: Process? = null
    val argv = ArrayList<String>()
    argv.add(prootPath(c).absolutePath)
    if (verbose) {
      argv.add("-v")
      argv.add("9")
    }
    argv.add("-0")
    argv.add("--link2symlink")
    argv.add("--kill-on-exit")
    argv.addAll(targetCmd)
    return try {
      val pb = ProcessBuilder(argv)
      pb.redirectErrorStream(true)
      val env = pb.environment()
      env["PROOT_LOADER"] = loaderPath(c).absolutePath
      env["PROOT_TMP_DIR"] = File(dir(c), "tmp").absolutePath
      env["LD_LIBRARY_PATH"] = ldLibraryPath(c)
      if (noSeccomp) env["PROOT_NO_SECCOMP"] = "1" else env.remove("PROOT_NO_SECCOMP")
      if (verbose) env["PROOT_VERBOSE"] = "9" else env.remove("PROOT_VERBOSE")
      env["PROOT_IGNORE_MISSING_BINDINGS"] = "1"
      p = pb.start()
      val finished = p.waitFor(20, TimeUnit.SECONDS)
      if (!finished) {
        p.destroyForcibly()
        p.waitFor(2, TimeUnit.SECONDS)
        PreflightResult(-1, readAll(p.inputStream), timedOut = true, argv = argv)
      } else {
        PreflightResult(p.exitValue(), readAll(p.inputStream), timedOut = false, argv = argv)
      }
    } catch (e: Exception) {
      PreflightResult(-1, "", timedOut = false, argv = argv, error = e)
    } finally {
      if (p != null && p.isAlive) p.destroyForcibly()
    }
  }

  private fun isPreflightSuccess(res: PreflightResult, marker: String): Boolean =
    !res.timedOut && res.error == null && res.rc == 0 && res.output.contains(marker, ignoreCase = true)

  fun preflightProot(c: Context, progress: (String) -> Unit): Boolean {
    ensureDirs(c)
    var usedNoSeccomp = useNoSeccomp(c)
    var res = runPreflightAttempt(c, usedNoSeccomp)
    var ok = isPreflightSuccess(res, "probe-ok")

    if (!ok && !usedNoSeccomp && !res.timedOut && res.error == null && needsNoSeccompFallback(res.rc, res.output)) {
      say(progress, "kernel seccomp workaround needed — retrying with PROOT_NO_SECCOMP=1...")
      usedNoSeccomp = true
      res = runPreflightAttempt(c, noSeccomp = true)
      ok = isPreflightSuccess(res, "probe-ok")
      if (ok) {
        writeMarker(noSeccompMarker(c), "1\n")
      }
    }

    if (!ok && !res.timedOut && res.error == null) {
      val selfCmd = listOf(prootPath(c).absolutePath, "--version")
      var selfRes = runPreflightAttempt(c, usedNoSeccomp, targetCmd = selfCmd)
      var selfOk = isPreflightSuccess(selfRes, "proot")
      if (!selfOk && !usedNoSeccomp && !selfRes.timedOut && selfRes.error == null && needsNoSeccompFallback(selfRes.rc, selfRes.output)) {
        usedNoSeccomp = true
        selfRes = runPreflightAttempt(c, noSeccomp = true, targetCmd = selfCmd)
        selfOk = isPreflightSuccess(selfRes, "proot")
        if (selfOk) writeMarker(noSeccompMarker(c), "1\n")
      }
      if (selfOk) {
        res = selfRes
        ok = true
      }
    }

    if (ok) {
      File(dir(c), "preflight-report.txt").delete()
      say(progress, if (usedNoSeccomp) "proot host preflight passed (PROOT_NO_SECCOMP=1)" else "proot host preflight passed")
      return true
    }

    val diagOutput = buildString {
      append(res.output)
      if (!res.timedOut && res.error == null) {
        val vRes = runPreflightAttempt(c, usedNoSeccomp, verbose = true)
        val vTail = vRes.output.trim().let { if (it.length <= 3000) it else it.substring(it.length - 3000) }
        if (vTail.isNotBlank()) {
          append("\n--- verbose (-v 9) ---\n").append(vTail)
        }
      }
    }

    when {
      res.error != null -> {
        val e = res.error!!
        writePreflightReport(c, "exception=${e.javaClass.simpleName}: ${e.message}", res.argv, diagOutput, usedNoSeccomp)
        say(progress, "proot host preflight failed: ${e.javaClass.simpleName}")
      }
      res.timedOut -> {
        writePreflightReport(c, "timeout after 20 seconds", res.argv, diagOutput, usedNoSeccomp)
        say(progress, "proot host preflight timed out")
      }
      else -> {
        val failure = preflightFailureLabel(res.rc)
        writePreflightReport(c, "exit=${res.rc} ($failure)", res.argv, diagOutput, usedNoSeccomp)
        say(progress, "proot host preflight failed: $failure")
      }
    }
    return false
  }

  private fun preflightFailureLabel(rc: Int): String = when (rc) {
    159 -> "SIGSYS (system call blocked by Android kernel policy)"
    139 -> "SIGSEGV (native process crashed)"
    126 -> "execution denied (permission or executable format)"
    127 -> "executable or required loader not found"
    else -> if (rc < 0) "process did not return an exit status" else "process exited unsuccessfully"
  }

  private fun writePreflightReport(c: Context, result: String, argv: List<String>, output: String, noSeccomp: Boolean) {
    try {
      val report = buildString {
        append("result: ").append(result).append('\n')
        append("command: ").append(argv.joinToString(" ")).append('\n')
        append("PROOT_LOADER: ").append(loaderPath(c).absolutePath).append('\n')
        append("PROOT_TMP_DIR: ").append(File(dir(c), "tmp").absolutePath).append('\n')
        append("LD_LIBRARY_PATH: ").append(ldLibraryPath(c)).append('\n')
        append("PROOT_NO_SECCOMP: ").append(if (noSeccomp) "1" else "unset").append('\n')
        append("output:\n").append(output)
      }
      writeText(File(dir(c), "preflight-report.txt"), report)
    } catch (_: Exception) {}
  }

  fun preflightReport(c: Context): String {
    val f = File(dir(c), "preflight-report.txt")
    if (!f.isFile) return ""
    return try { f.readText() } catch (e: Exception) { "report unreadable: ${e.javaClass.simpleName}" }
  }

  private fun httpGet(url: String, auth: String?, accept: String?, timeoutMs: Int): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = timeoutMs
    conn.readTimeout = timeoutMs
    conn.useCaches = false
    if (auth != null) conn.setRequestProperty("Authorization", "Bearer $auth")
    if (accept != null) conn.setRequestProperty("Accept", accept)
    val code = conn.responseCode
    if (code != 200) {
      conn.disconnect()
      throw IOException("HTTP $code from ${hostOf(url)}")
    }
    val body = readAll(conn.inputStream)
    conn.disconnect()
    return body
  }

  private fun hostOf(url: String): String = try { URL(url).host } catch (_: Exception) { url }

  private fun resolveLayer(): String {
    val tok = httpGet(REG_AUTH, null, null, 15_000)
    val token = JSONObject(tok).optString("token", "").takeIf { it.isNotEmpty() }
      ?: throw IOException("registry auth failed")
    val list = httpGet(
      REG + "manifests/" + TAG_VER, token,
      "application/vnd.docker.distribution.manifest.list.v2+json," +
        " application/vnd.oci.image.index.v1+json", 20_000
    )
    val lm = JSONObject(list)
    val mans = lm.optJSONArray("manifests") ?: throw IOException("no manifest list")
    var armDigest: String? = null
    for (i in 0 until mans.length()) {
      val m = mans.optJSONObject(i) ?: continue
      val p = m.optJSONObject("platform") ?: continue
      if (p.optString("os") == "linux" && p.optString("architecture") == "arm64") {
        armDigest = m.optString("digest", "").takeIf { it.isNotEmpty() }
        break
      }
    }
    if (armDigest == null) throw IOException("no linux/arm64 manifest for $TAG_VER")
    val man = httpGet(
      REG + "manifests/" + armDigest, token,
      "application/vnd.docker.distribution.manifest.v2+json," +
        " application/vnd.oci.image.manifest.v1+json", 20_000
    )
    val layers = JSONObject(man).optJSONArray("layers")
    if (layers == null || layers.length() == 0) throw IOException("image has no layers")
    val digest = layers.optJSONObject(0)?.optString("digest", "").orEmpty()
    if (digest.isEmpty()) throw IOException("layer digest missing")
    return digest
  }

  private fun downloadBlob(digest: String, dst: File, progress: (String) -> Unit) {
    val tokBody = httpGet(REG_AUTH, null, null, 15_000)
    val token = JSONObject(tokBody).optString("token", "").takeIf { it.isNotEmpty() }
      ?: throw IOException("registry auth failed")
    val conn = URL(REG + "blobs/" + digest).openConnection() as HttpURLConnection
    conn.connectTimeout = 20_000
    conn.readTimeout = 60_000
    conn.useCaches = false
    conn.setRequestProperty("Authorization", "Bearer $token")
    if (conn.responseCode != 200) throw IOException("blob HTTP ${conn.responseCode}")
    val total = conn.contentLengthLong
    val tmp = File(dst.parentFile, dst.name + ".part")
    conn.inputStream.use { input ->
      FileOutputStream(tmp).use { out ->
        val buf = ByteArray(1 shl 16)
        var done = 0L
        var n: Int
        while (input.read(buf).also { n = it } > 0) {
          out.write(buf, 0, n)
          done += n
          if (total > 0 && done % (8 shl 20) < buf.size) {
            say(progress, "downloading Debian rootfs... ${done / (1 shl 20)} MB / ${total / (1 shl 20)} MB")
          }
        }
      }
    }
    if (dst.exists()) dst.delete()
    if (!tmp.renameTo(dst)) throw IOException("blob rename failed")
  }

  fun installAgy(c: Context, progress: (String) -> Unit): Boolean {
    ensureDirs(c)
    if (!extracted(c)) {
      throw IOException("Debian rootfs is not installed. Open Debian sandbox and tap Install first.")
    }
    val manifest = httpGet(AGY_MANIFEST, null, null, 20_000)
    val obj = JSONObject(manifest)
    val version = obj.optString("version", "")
    val url = obj.optString("url", "")
    val sha = obj.optString("sha512", "")
    if (url.isBlank() || sha.isBlank()) throw IOException("agent manifest is incomplete")

    val dst = agyPath(c)
    if (dst.isFile && sha512(dst).equals(sha, ignoreCase = true)) {
      if (version.isNotBlank()) writeMarker(File(dir(c), ".agy-version"), "$version\n")
      say(progress, "agent engine $version ready")
      return true
    }

    val archive = File(c.cacheDir, "agy-release.tar.gz")
    say(progress, "downloading official agent engine $version...")
    downloadUrl(url, archive, progress, "agent engine")
    val actual = sha512(archive)
    if (!actual.equals(sha, ignoreCase = true)) {
      archive.delete()
      throw IOException("agent engine checksum mismatch")
    }

    val stage = File(c.cacheDir, "agy-stage")
    if (stage.exists()) stage.deleteRecursively()
    stage.mkdirs()
    FileInputStream(archive).use { TarGz.extractAll(it, stage, true, progress) }
    val binary = File(stage, "antigravity")
    if (!binary.isFile) throw IOException("agent archive has no antigravity binary")
    dst.parentFile?.mkdirs()
    if (dst.exists()) dst.delete()
    if (!binary.renameTo(dst)) throw IOException("cannot install agent engine")
    dst.setExecutable(true, false)
    archive.delete()
    stage.deleteRecursively()
    if (version.isNotBlank()) writeMarker(File(dir(c), ".agy-version"), "$version\n")
    say(progress, "agent engine $version installed")
    return true
  }

  private fun downloadUrl(url: String, dst: File, progress: (String) -> Unit, label: String) {
    var current = url
    var conn: HttpURLConnection? = null
    for (hop in 0 until 6) {
      val c = URL(current).openConnection() as HttpURLConnection
      c.connectTimeout = 20_000
      c.readTimeout = 60_000
      c.useCaches = false
      c.instanceFollowRedirects = true
      val code = c.responseCode
      if (code in listOf(301, 302, 303, 307, 308)) {
        val next = c.getHeaderField("Location")
        c.disconnect()
        if (next.isNullOrBlank()) throw IOException("$label redirect missing Location")
        current = URL(URL(current), next).toString()
        continue
      }
      if (code != 200) {
        c.disconnect()
        throw IOException("$label HTTP $code")
      }
      conn = c
      break
    }
    if (conn == null) throw IOException("$label too many redirects")
    val total = conn.contentLengthLong
    val tmp = File(dst.parentFile, dst.name + ".part")
    conn.inputStream.use { input ->
      FileOutputStream(tmp).use { out ->
        val buf = ByteArray(1 shl 16)
        var done = 0L
        var n: Int
        while (input.read(buf).also { n = it } > 0) {
          out.write(buf, 0, n)
          done += n
          if (total > 0 && done % (8 shl 20) < buf.size) {
            say(progress, "downloading $label... ${done / (1 shl 20)} MB / ${total / (1 shl 20)} MB")
          }
        }
      }
    }
    conn.disconnect()
    if (dst.exists()) dst.delete()
    if (!tmp.renameTo(dst)) throw IOException("$label rename failed")
  }

  private fun isElf(f: File): Boolean = try {
    FileInputStream(f).use { input ->
      val m = ByteArray(4)
      input.read(m) == 4 && m[0] == 0x7f.toByte() && m[1] == 'E'.code.toByte() &&
        m[2] == 'L'.code.toByte() && m[3] == 'F'.code.toByte()
    }
  } catch (_: Exception) {
    false
  }

  private fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(f).use { input ->
      val buf = ByteArray(1 shl 20)
      var n: Int
      while (input.read(buf).also { n = it } > 0) md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { b -> String.format("%02x", b) }
  }

  private fun sha512(f: File): String {
    val md = MessageDigest.getInstance("SHA-512")
    FileInputStream(f).use { input ->
      val buf = ByteArray(1 shl 20)
      var n: Int
      while (input.read(buf).also { n = it } > 0) md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { b -> String.format("%02x", b) }
  }

  private fun extract(c: Context, blob: File, progress: (String) -> Unit) {
    val rootfs = rootfsDir(c)
    rootfs.mkdirs()
    FileInputStream(blob).use { input ->
      TarGz.extractAll(input, rootfs, true, progress) { destDir, name, target, exec ->
        debLink(destDir, name, target, exec)
      }
    }
  }

  private fun debLink(destDir: File, name: String, target: String, exec: Boolean) {
    try {
      val dst = File(destDir, name)
      dst.parentFile?.mkdirs()
      if (dst.exists()) dst.delete()
      var t = target
      if (t.startsWith("/")) t = relFromRoot(name, t.substring(1))
      try {
        Os.symlink(t, dst.absolutePath)
      } catch (_: Exception) {
        return
      }
      if (exec) dst.setExecutable(true, false)
    } catch (_: Exception) {}
  }

  private fun relFromRoot(linkName: String, rootRel: String): String {
    var depth = 0
    for (ch in linkName) if (ch == '/') depth++
    val b = StringBuilder()
    for (i in 0 until depth) b.append("../")
    b.append(rootRel)
    return b.toString()
  }

  private fun configure(c: Context) {
    val rootfs = rootfsDir(c)
    writeText(
      File(rootfs, "etc/apt/sources.list"),
      "deb http://deb.debian.org/debian $TAG_VER main contrib non-free non-free-firmware\n" +
        "deb http://security.debian.org/debian-security $TAG_VER-security main contrib non-free non-free-firmware\n"
    )
    File(rootfs, "etc/apt/sources.list.d").listFiles()?.forEach { it.delete() }
    writeText(
      File(rootfs, "etc/resolv.conf"),
      "nameserver 127.0.0.1\n# DNS rides on http_proxy (in-app bridge)\n"
    )
    writeText(
      File(rootfs, "etc/apt/apt.conf.d/99antigravity"),
      "APT::Install-Recommends \"false\";\n" +
        "Acquire::Retries \"3\";\n" +
        "Dpkg::Options { \"--force-confnew\"; };\n"
    )
    writeText(
      File(rootfs, "root/.gitconfig"),
      "[safe]\n\tdirectory = *\n" +
        "[http]\n\tlowSpeedLimit = 1000\n\tlowSpeedTime = 30\n\tpostBuffer = 524288000\n"
    )
    File(rootfs, "root/project").mkdirs()
    File(rootfs, "tmp").mkdirs()
  }

  private fun writeMarker(f: File, s: String) {
    writeText(f, s)
  }

  fun prootArgv(c: Context, command: String): ArrayList<String> {
    val rootfs = rootfsDir(c).absolutePath
    val home = homeDir(c).absolutePath
    val a = ArrayList<String>()
    a.add(prootPath(c).absolutePath)
    a.add("--rootfs=$rootfs")
    a.add("--cwd=/root")
    a.add("-0")
    a.add("--kill-on-exit")
    a.add("--link2symlink")
    a.add("--bind=/dev")
    a.add("--bind=/proc")
    a.add("--bind=/sys")
    val workspace = File(c.filesDir, "projects")
    val bind = if (workspace.isDirectory) workspace else c.filesDir
    File(rootfsDir(c), "root/project").mkdirs()
    a.add("--bind=${bind.absolutePath}:/root/project")
    val dl = File("/storage/emulated/0/Download")
    if (dl.isDirectory) a.add("--bind=${dl.absolutePath}:${dl.absolutePath}")
    a.add("--bind=$home:$home")
    a.add("/bin/bash")
    a.add("-c")
    a.add(command)
    return a
  }

  /**
   * Use Antigravity's remote/headless OAuth mode for both login and ACP.
   * Keeping these markers identical makes the CLI use the same non-keyring
   * credential store in the PRoot guest for sign-in and later chat sessions.
   */
  fun agyProcess(c: Context, command: String): ProcessBuilder {
    val pb = guestProcess(c, command)
    val env = pb.environment()
    env["SSH_CONNECTION"] = "127.0.0.1 22 127.0.0.1 22"
    env["SSH_CLIENT"] = "127.0.0.1 22 22"
    return pb
  }
  fun guestProcess(c: Context, command: String): ProcessBuilder {
    ensureDirs(c)
    ensureAgySettings(c)
    val pb = ProcessBuilder(prootArgv(c, command))
    pb.redirectErrorStream(true)
    val e = pb.environment()
    val rootfs = rootfsDir(c).absolutePath
    e["PROOT_LOADER"] = loaderPath(c).absolutePath
    e["PROOT_TMP_DIR"] = File(dir(c), "tmp").absolutePath
    e["LD_LIBRARY_PATH"] = ldLibraryPath(c)
    e["PROOT_IGNORE_MISSING_BINDINGS"] = "1"
    if (useNoSeccomp(c)) e["PROOT_NO_SECCOMP"] = "1" else e.remove("PROOT_NO_SECCOMP")

    val pp = ProxyServer.ensureStarted(c)
    if (pp > 0) {
      val px = "http://127.0.0.1:$pp"
      e["http_proxy"] = px
      e["https_proxy"] = px
      e["HTTP_PROXY"] = px
      e["HTTPS_PROXY"] = px
      val no = "127.0.0.1,localhost,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16"
      e["no_proxy"] = no
      e["NO_PROXY"] = no
    }
    e["DEBIAN_FRONTEND"] = "noninteractive"
    e["HOME"] = "/root"
    // Pin OpenCode's XDG locations to the same guest paths used by
    // writeOpencodeConfig(). Do not inherit Android/Termux XDG overrides:
    // they can redirect auth.json and opencode.json away from the files
    // the app just wrote.
    e["XDG_DATA_HOME"] = "/root/.local/share"
    e["XDG_CONFIG_HOME"] = "/root/.config"
    e["XDG_CACHE_HOME"] = "/root/.cache"
    e["XDG_STATE_HOME"] = "/root/.local/state"
    e["USER"] = "root"
    e["LOGNAME"] = "root"
    e["PWD"] = "/root"
    e["SHELL"] = "/bin/bash"
    e["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    e["TMPDIR"] = "/tmp"
    e["TERM"] = "xterm-256color"
    // Never let a host-side Termux environment leak into the sandbox: the
    // agent must resolve its shell from the guest, not /data/data/com.termux.
    e.remove("LD_PRELOAD")
    e.remove("PREFIX")
    e.remove("TERMUX_VERSION")
    if (File(rootfs, "etc/ssl/certs/ca-certificates.crt").isFile) {
      val ca = "/etc/ssl/certs/ca-certificates.crt"
      e["SSL_CERT_FILE"] = ca
      e["CURL_CA_BUNDLE"] = ca
      e["GIT_SSL_CAINFO"] = ca
      e["REQUESTS_CA_BUNDLE"] = ca
      e["PIP_CERT"] = ca
    }
    val gh = c.getSharedPreferences("github_settings", Context.MODE_PRIVATE)
      .getString("pat", null)
    if (!gh.isNullOrBlank()) {
      val token = gh.trim()
      e["GH_TOKEN"] = token
      val basic = Base64.encodeToString(
        "x-access-token:$token".toByteArray(Charsets.UTF_8),
        Base64.NO_WRAP
      )
      e["GIT_CONFIG_COUNT"] = "1"
      e["GIT_CONFIG_KEY_0"] = "http.https://github.com/.extraheader"
      e["GIT_CONFIG_VALUE_0"] = "AUTHORIZATION: basic $basic"
    }
    return pb
  }

  fun runGuest(c: Context, command: String, out: StringBuilder?, timeoutSec: Int): Int {
    var p: Process? = null
    var watchdog: Thread? = null
    try {
      p = guestProcess(c, command).start()
      val fp = p
      watchdog = Thread({
        try {
          Thread.sleep(maxOf(0L, timeoutSec.toLong()) * 1000L)
          fp.destroyForcibly()
        } catch (_: InterruptedException) {}
      }, "antigravity-guest-timeout").apply {
        isDaemon = true
        start()
      }
      val s = readAll(p.inputStream)
      out?.append(s)
      if (!p.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)) {
        p.destroy()
        return -1
      }
      return p.exitValue()
    } catch (e: Exception) {
      out?.append(e.toString())
      return -1
    } finally {
      watchdog?.interrupt()
      if (p != null && p.isAlive) {
        try { p.destroyForcibly() } catch (_: Exception) {}
      }
    }
  }

  fun probe(c: Context, progress: (String) -> Unit): Boolean {
    ensureDirs(c)
    if (!extracted(c)) {
      say(progress, "Debian rootfs not installed yet — running proot host preflight...")
      File(dir(c), "probe-report.txt").delete()
      return try {
        unpackBinaries(c)
        preflightProot(c, progress)
      } catch (e: Exception) {
        say(progress, "proot host preflight failed: ${e.message}")
        false
      }
    }
    return try {
      val out = StringBuilder()
      var rc = runGuest(c, "echo probe-ok", out, 30)
      var ok = rc == 0 && out.toString().contains("probe-ok")
      if (!ok && !useNoSeccomp(c) && needsNoSeccompFallback(rc, out.toString())) {
        say(progress, "retrying guest proot probe with PROOT_NO_SECCOMP=1...")
        writeMarker(noSeccompMarker(c), "1\n")
        out.setLength(0)
        rc = runGuest(c, "echo probe-ok", out, 30)
        ok = rc == 0 && out.toString().contains("probe-ok")
      }
      if (ok) {
        writeMarker(File(dir(c), ".probe"), "ok\n")
        File(dir(c), "probe-report.txt").delete()
        say(progress, "proot probe passed")
      } else {
        File(dir(c), ".probe").delete()
        try {
          val rep = "proot probe failed  rc=$rc\nargv: ${prootArgv(c, "echo probe-ok").joinToString(" ")}\nPROOT_NO_SECCOMP: ${if (useNoSeccomp(c)) "1" else "unset"}\noutput:\n$out\n"
          writeText(File(dir(c), "probe-report.txt"), rep)
        } catch (_: Exception) {}
        say(progress, "proot probe failed (rc=$rc): $out")
      }
      ok
    } catch (e: Exception) {
      File(dir(c), ".probe").delete()
      try { writeText(File(dir(c), "probe-report.txt"), "proot probe crashed: $e\n") } catch (_: Exception) {}
      say(progress, "proot probe crashed: $e")
      false
    }
  }

  fun aptRecoveryCommand(): String =
    "set -e; " +
      "export DEBIAN_FRONTEND=noninteractive; " +
      "apt-get update; " +
      "mkdir -p /tmp/antigravity-debconf; " +
      "cd /tmp/antigravity-debconf; " +
      "rm -f ./*.deb; " +
      "apt-get download debconf perl-base; " +
      "set -- ./*.deb; " +
      "test -f \$1; " +
      "for f in \$@; do dpkg-deb -x \$f /; done; " +
      "test -x /usr/bin/perl; " +
      "test -x /usr/sbin/dpkg-preconfigure; " +
      "test -x /usr/share/debconf/frontend; " +
      "/usr/bin/perl -e 'print qq(perl-ok)'; " +
      "dpkg --configure -a; " +
      "apt-get install -y --no-install-recommends git ca-certificates; " +
      "git --version; " +
      "test -s /etc/ssl/certs/ca-certificates.crt; " +
      "if dpkg --audit | grep -q .; then exit 1; fi"

  private fun aptBootstrap(c: Context, progress: (String) -> Unit): Boolean {
    File(dir(c), ".apt-ready").delete()
    val out = StringBuilder()
    val rc = runGuest(c, aptRecoveryCommand(), out, 900)
    if (rc != 0) {
      say(progress, "apt/debconf file recovery failed (rc=$rc): ${tail(out)}")
      return false
    }
    if (!out.contains("git version")) {
      say(progress, "apt recovery completed without Git verification output: ${tail(out)}")
      return false
    }
    return try {
      writeMarker(File(dir(c), ".apt-ready"), "debconf + dpkg + git + ca-certificates verified\n")
      say(progress, "apt + debconf + git + CA verified: ${tail(out)}")
      true
    } catch (e: IOException) {
      say(progress, "could not save apt-ready marker: $e")
      false
    }
  }

  private fun tail(out: StringBuilder): String {
    val s = out.toString().trim()
    return if (s.length <= 2400) s else s.substring(s.length - 2400)
  }

  private fun copyAssetExec(c: Context, name: String, dst: File) {
    c.assets.open(name).use { input ->
      val tmp = File(dst.parentFile, dst.name + ".part")
      FileOutputStream(tmp).use { output ->
        val buf = ByteArray(64 * 1024)
        var n: Int
        while (input.read(buf).also { n = it } > 0) output.write(buf, 0, n)
      }
      if (dst.exists()) dst.delete()
      if (!tmp.renameTo(dst)) throw IOException("rename failed: $dst")
    }
    makeExec(dst)
  }

  private fun makeExec(f: File) {
    try {
      Os.chmod(f.absolutePath, 493)
    } catch (_: Exception) {
      f.setExecutable(true, false)
    }
  }

  private fun writeText(f: File, s: String) {
    f.parentFile?.mkdirs()
    FileOutputStream(f).use { it.write(s.toByteArray(Charsets.UTF_8)) }
  }

  private fun readAll(input: InputStream): String = input.use { it.readBytes().toString(Charsets.UTF_8) }

  private fun sizeOf(f: File): Long {
    if (!f.exists()) return 0
    if (f.isFile) return f.length()
    val children = f.listFiles() ?: return 0
    var total = 0L
    for (ch in children) total += sizeOf(ch)
    return total
  }

  fun human(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.1f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 -> String.format("%.0f MB", bytes / 1048576.0)
    else -> String.format("%.0f KB", bytes / 1024.0)
  }
}
