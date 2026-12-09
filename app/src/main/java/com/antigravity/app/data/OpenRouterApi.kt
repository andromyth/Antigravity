package com.antigravity.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class OpenRouterMessage(val role: String, val content: String)

class OpenRouterApi(private val client: OkHttpClient) {
  suspend fun chat(apiKey: String, model: String, messages: List<OpenRouterMessage>): String =
    withContext(Dispatchers.IO) {
      val arr = JSONArray()
      for (m in messages) arr.put(JSONObject().put("role", m.role).put("content", m.content))
      val payload = JSONObject()
        .put("model", model)
        .put("messages", arr)
      val request = Request.Builder()
        .url("https://openrouter.ai/api/v1/chat/completions")
        .header("Authorization", "Bearer $apiKey")
        .header("HTTP-Referer", "https://github.com/andromyth/Antigravity")
        .header("X-Title", "Antigravity Mobile")
        .post(payload.toString().toRequestBody("application/json".toMediaType()))
        .build()
      client.newCall(request).execute().use { response ->
        val body = response.body?.string() ?: ""
        if (!response.isSuccessful) throw Exception("OpenRouter ${response.code}: $body")
        val obj = JSONObject(body)
        val message = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        val content = message?.optString("content").orEmpty()
        if (content.isBlank()) throw Exception("OpenRouter returned an empty response")
        content
      }
    }
}
