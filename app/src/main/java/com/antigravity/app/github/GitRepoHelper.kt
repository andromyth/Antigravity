package com.antigravity.app.github

import android.content.Context
import com.antigravity.app.sandbox.Debian
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class GitRepoInfo(
  val isRepo: Boolean,
  val repoName: String,
  val cwd: String,
  val hostDir: File?,
  val branch: String? = null,
  val remoteUrl: String? = null,
  val githubOwner: String? = null,
  val githubRepo: String? = null,
  val modifiedCount: Int = 0,
  val untrackedCount: Int = 0,
  val isClean: Boolean = true,
  val rawStatus: String = ""
) {
  val hasGitHubRemote: Boolean
    get() = !githubOwner.isNullOrBlank() && !githubRepo.isNullOrBlank()

  val githubSlug: String?
    get() = if (hasGitHubRemote) "$githubOwner/$githubRepo" else null

  val githubWebUrl: String?
    get() = if (hasGitHubRemote) "https://github.com/$githubOwner/$githubRepo" else null
}

object GitRepoHelper {

  fun resolveHostDir(context: Context, cwd: String): File {
    val trimmed = cwd.trim()
    return if (trimmed == "/root/project" || trimmed.startsWith("/root/project/")) {
      val projectsRoot = File(context.filesDir, "projects")
      val relative = trimmed.removePrefix("/root/project").trimStart('/')
      if (relative.isEmpty()) projectsRoot else File(projectsRoot, relative)
    } else {
      File(trimmed)
    }
  }

  fun inspect(context: Context, cwd: String): GitRepoInfo {
    val hostDir = resolveHostDir(context, cwd)
    val gitDir = File(hostDir, ".git")
    if (!gitDir.exists()) {
      return GitRepoInfo(
        isRepo = false,
        repoName = hostDir.name.ifBlank { "workspace" },
        cwd = cwd,
        hostDir = hostDir
      )
    }

    // Parse branch from HEAD
    var branch: String? = null
    runCatching {
      val headFile = if (gitDir.isDirectory) File(gitDir, "HEAD") else null
      if (headFile != null && headFile.exists()) {
        val line = headFile.readText().trim()
        branch = if (line.startsWith("ref: refs/heads/")) {
          line.removePrefix("ref: refs/heads/").trim()
        } else {
          line.take(7) // detached commit SHA
        }
      }
    }

    // Parse remote from config
    var remoteUrl: String? = null
    var owner: String? = null
    var repo: String? = null
    runCatching {
      val configFile = if (gitDir.isDirectory) File(gitDir, "config") else null
      if (configFile != null && configFile.exists()) {
        val text = configFile.readText()
        val match = Regex("""\[remote\s+"origin"\][^\[]*?url\s*=\s*(.+)""").find(text)
        if (match != null) {
          remoteUrl = match.groupValues[1].trim()
          val parsed = parseGithubSlug(remoteUrl!!)
          if (parsed != null) {
            owner = parsed.first
            repo = parsed.second
          }
        }
      }
    }

    return GitRepoInfo(
      isRepo = true,
      repoName = hostDir.name.ifBlank { "repo" },
      cwd = cwd,
      hostDir = hostDir,
      branch = branch ?: "main",
      remoteUrl = remoteUrl,
      githubOwner = owner,
      githubRepo = repo
    )
  }

  fun parseGithubSlug(remoteUrl: String): Pair<String, String>? {
    val clean = remoteUrl.trim().removeSuffix(".git")
    // Match https://github.com/owner/repo or git@github.com:owner/repo
    val httpsRegex = Regex("""(?:https?://(?:[^@]+@)?github\.com/)([^/]+)/([^/]+)""")
    val sshRegex = Regex("""git@github\.com:([^/]+)/([^/]+)""")

    httpsRegex.find(clean)?.let {
      return it.groupValues[1] to it.groupValues[2]
    }
    sshRegex.find(clean)?.let {
      return it.groupValues[1] to it.groupValues[2]
    }
    return null
  }

  suspend fun getLiveGitStatus(context: Context, cwd: String): GitRepoInfo = withContext(Dispatchers.IO) {
    val basic = inspect(context, cwd)
    if (!basic.isRepo) return@withContext basic

    if (!Debian.probeOk(context) || !Debian.aptReady(context)) {
      return@withContext basic
    }

    val output = StringBuilder()
    val code = Debian.runGuest(context, "cd ${shellQuote(cwd)} && git status --short", output, 15)
    if (code != 0) {
      return@withContext basic
    }

    val raw = output.toString().trim()
    if (raw.isEmpty()) {
      return@withContext basic.copy(isClean = true, modifiedCount = 0, untrackedCount = 0, rawStatus = "Clean working directory")
    }

    var modified = 0
    var untracked = 0
    raw.lines().forEach { line ->
      val l = line.trimStart()
      if (l.startsWith("??")) untracked++
      else if (l.isNotEmpty()) modified++
    }

    basic.copy(
      isClean = false,
      modifiedCount = modified,
      untrackedCount = untracked,
      rawStatus = raw
    )
  }

  suspend fun getGitDiff(context: Context, cwd: String): String = withContext(Dispatchers.IO) {
    if (!Debian.probeOk(context) || !Debian.aptReady(context)) return@withContext "(Debian git sandbox not available)"
    val output = StringBuilder()
    val code = Debian.runGuest(context, "cd ${shellQuote(cwd)} && git diff HEAD 2>&1", output, 20)
    val res = output.toString().trim()
    if (res.isEmpty() && code == 0) "No uncommitted changes." else res
  }

  suspend fun getGitLog(context: Context, cwd: String, count: Int = 10): String = withContext(Dispatchers.IO) {
    if (!Debian.probeOk(context) || !Debian.aptReady(context)) return@withContext "(Debian git sandbox not available)"
    val output = StringBuilder()
    val code = Debian.runGuest(context, "cd ${shellQuote(cwd)} && git log -n $count --pretty=format:'%h - %an (%cr): %s' 2>&1", output, 15)
    val res = output.toString().trim()
    if (res.isEmpty() && code == 0) "No commits yet." else res
  }

  suspend fun getGitBranches(context: Context, cwd: String): String = withContext(Dispatchers.IO) {
    if (!Debian.probeOk(context) || !Debian.aptReady(context)) return@withContext "(Debian git sandbox not available)"
    val output = StringBuilder()
    Debian.runGuest(context, "cd ${shellQuote(cwd)} && git branch -a 2>&1", output, 15)
    output.toString().trim().ifBlank { "main" }
  }

  suspend fun runGitCommand(context: Context, cwd: String, command: String): Pair<Int, String> = withContext(Dispatchers.IO) {
    if (!Debian.probeOk(context) || !Debian.aptReady(context)) {
      return@withContext -1 to "Debian git environment is not initialized"
    }
    val output = StringBuilder()
    val fullCmd = "cd ${shellQuote(cwd)} && git $command 2>&1"
    val code = Debian.runGuest(context, fullCmd, output, 60)
    code to output.toString().trim()
  }

  private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
