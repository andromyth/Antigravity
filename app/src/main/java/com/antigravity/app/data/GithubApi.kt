package com.antigravity.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class GithubUser(val login: String, val name: String?)
data class GithubWorkflow(val id: Long, val name: String, val path: String, val state: String)
data class GithubRun(
  val id: Long,
  val name: String?,
  val status: String,
  val conclusion: String?,
  val htmlUrl: String?,
  val createdAt: String?
)
data class GithubPr(
  val number: Long,
  val title: String,
  val state: String,
  val htmlUrl: String?,
  val user: String?,
  val headBranch: String?,
  val baseBranch: String?
)
data class GithubIssue(
  val number: Long,
  val title: String,
  val state: String,
  val htmlUrl: String?,
  val user: String?
)

class GithubApiException(code: Int, body: String) : Exception("$code ${body.take(600)}")

class GithubApi(private val client: OkHttpClient, private val token: String) {
  private fun builder(url: HttpUrl): Request.Builder =
    Request.Builder()
      .url(url)
      .header("Authorization", "Bearer $token")
      .header("Accept", "application/vnd.github+json")
      .header("X-GitHub-Api-Version", "2022-11-28")
      .header("User-Agent", "Antigravity-Mobile")

  private fun repos(vararg parts: String): HttpUrl.Builder {
    val b = HttpUrl.Builder().scheme("https").host("api.github.com").addPathSegment("repos")
    parts.forEach { b.addPathSegment(it) }
    return b
  }

  suspend fun verify(): GithubUser = withContext(Dispatchers.IO) {
    val url = HttpUrl.Builder().scheme("https").host("api.github.com").addPathSegment("user").build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      val obj = JSONObject(body)
      GithubUser(obj.optString("login", ""), obj.stringOrNull("name"))
    }
  }

  suspend fun listWorkflows(owner: String, repo: String): List<GithubWorkflow> = withContext(Dispatchers.IO) {
    val url = repos(owner, repo, "actions", "workflows")
      .addQueryParameter("per_page", "100")
      .build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      val arr = JSONObject(body).optJSONArray("workflows") ?: JSONArray()
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        GithubWorkflow(
          o.optLong("id"),
          o.optString("name", ""),
          o.optString("path", ""),
          o.optString("state", "")
        )
      }
    }
  }

  suspend fun listRuns(owner: String, repo: String, workflow: String? = null): List<GithubRun> = withContext(Dispatchers.IO) {
    val b = if (workflow.isNullOrBlank()) {
      repos(owner, repo, "actions", "runs")
    } else {
      repos(owner, repo, "actions", "workflows", workflow, "runs")
    }
    val url = b.addQueryParameter("per_page", "10").build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      val arr = JSONObject(body).optJSONArray("workflow_runs") ?: JSONArray()
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        GithubRun(
          o.optLong("id"),
          o.stringOrNull("name"),
          o.optString("status", ""),
          o.stringOrNull("conclusion"),
          o.stringOrNull("html_url"),
          o.stringOrNull("created_at")
        )
      }
    }
  }

  suspend fun trigger(owner: String, repo: String, workflow: String, ref: String, inputsJson: String?) = withContext(Dispatchers.IO) {
    require(owner.isNotBlank()) { "Owner is required" }
    require(repo.isNotBlank()) { "Repo is required" }
    require(workflow.isNotBlank()) { "Workflow file or id is required" }
    require(ref.isNotBlank()) { "Ref (branch or tag) is required" }
    val obj = JSONObject().put("ref", ref)
    if (!inputsJson.isNullOrBlank()) obj.put("inputs", JSONObject(inputsJson))
    val url = repos(owner, repo, "actions", "workflows", workflow, "dispatches").build()
    val request = builder(url)
      .header("Content-Type", "application/json")
      .post(obj.toString().toRequestBody("application/json".toMediaType()))
      .build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      Unit
    }
  }

  suspend fun listPullRequests(owner: String, repo: String): List<GithubPr> = withContext(Dispatchers.IO) {
    val url = repos(owner, repo, "pulls")
      .addQueryParameter("state", "open")
      .addQueryParameter("per_page", "20")
      .build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      val arr = JSONArray(body)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        GithubPr(
          number = o.optLong("number"),
          title = o.optString("title", ""),
          state = o.optString("state", ""),
          htmlUrl = o.stringOrNull("html_url"),
          user = o.optJSONObject("user")?.stringOrNull("login"),
          headBranch = o.optJSONObject("head")?.stringOrNull("ref"),
          baseBranch = o.optJSONObject("base")?.stringOrNull("ref")
        )
      }
    }
  }

  suspend fun listIssues(owner: String, repo: String): List<GithubIssue> = withContext(Dispatchers.IO) {
    val url = repos(owner, repo, "issues")
      .addQueryParameter("state", "open")
      .addQueryParameter("per_page", "20")
      .build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      val arr = JSONArray(body)
      (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        if (o.has("pull_request")) return@mapNotNull null // filter out PRs
        GithubIssue(
          number = o.optLong("number"),
          title = o.optString("title", ""),
          state = o.optString("state", ""),
          htmlUrl = o.stringOrNull("html_url"),
          user = o.optJSONObject("user")?.stringOrNull("login")
        )
      }
    }
  }

  suspend fun getRepo(owner: String, repo: String): JSONObject = withContext(Dispatchers.IO) {
    val url = repos(owner, repo).build()
    val request = builder(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string().orEmpty()
      if (!response.isSuccessful) throw GithubApiException(response.code, body)
      JSONObject(body)
    }
  }
}

private fun JSONObject.stringOrNull(name: String): String? =
  if (has(name) && !isNull(name)) getString(name) else null
