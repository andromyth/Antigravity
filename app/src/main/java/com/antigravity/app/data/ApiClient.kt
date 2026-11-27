package com.antigravity.app.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/"
const val AGENT = "antigravity-preview-09-2026"

sealed class AuthMode {
  object None : AuthMode()
  data class ApiKey(val key: String) : AuthMode()
  data class OAuth(val accessToken: String) : AuthMode()
}

data class InputPart(val type: String, val text: String? = null, val data: String? = null, val mimeType: String? = null)

data class CreateRequest(
  val agent: String = AGENT,
  val input: List<InputPart> = emptyList(),
  val environment: String = "remote",
  val previousInteractionId: String? = null,
  val stream: Boolean = false,
  val background: Boolean = false
)

sealed class InteractionEvent {
  data class Created(val id: String, val status: String) : InteractionEvent()
  data class StatusUpdate(val status: String) : InteractionEvent()
  data class StepStart(val index: Int, val stepType: String?, val stepId: String?, val stepName: String?) : InteractionEvent()
  data class StepDelta(val index: Int, val deltaType: String?, val text: String?, val signature: String?) : InteractionEvent()
  data class StepStop(val index: Int) : InteractionEvent()
  data class Completed(val id: String, val status: String, val outputText: String?, val environmentId: String?) : InteractionEvent()
  data class Error(val message: String) : InteractionEvent()
}

data class InteractionResult(val id: String, val status: String, val environmentId: String?, val outputText: String?)

class ApiException(code: Int, body: String) : Exception("$code $body")

class InteractionsApi(private val client: OkHttpClient, private val auth: AuthMode) {
  suspend fun createNonStream(req: CreateRequest): InteractionResult =
    withContext(Dispatchers.IO) {
      val response = client.newCall(buildRequest(req, stream = false)).execute()
      response.use {
        val body = response.body?.string() ?: ""
        if (!response.isSuccessful) throw ApiException(response.code, body)
        val obj = JSONObject(body)
        InteractionResult(
          obj.optString("id", ""), obj.optString("status", ""),
          obj.optStringNull("environment_id"), obj.optStringNull("output_text")
        )
      }
    }

  suspend fun streamInteraction(req: CreateRequest, onEvent: suspend (InteractionEvent) -> Unit) =
    withContext(Dispatchers.IO) {
      val response = client.newCall(buildRequest(req, stream = true)).execute()
      response.use {
        if (!response.isSuccessful) {
          onEvent(InteractionEvent.Error("${response.code} ${response.body?.string() ?: ""}"))
          return@use
        }
        val source = response.body!!.source()
        var currentEvent = ""
        val dataBuf = StringBuilder()
        while (!source.exhausted()) {
          val line = source.readUtf8Line() ?: continue
          when {
            line.startsWith("event:") -> currentEvent = line.substringAfter("event:").trim()
            line.startsWith("data:") -> dataBuf.append(line.substringAfter("data:").trim())
            line.isBlank() -> { dispatch(currentEvent, dataBuf.toString(), onEvent); currentEvent = ""; dataBuf.setLength(0) }
          }
        }
        if (dataBuf.isNotEmpty()) dispatch(currentEvent, dataBuf.toString(), onEvent)
      }
    }

  suspend fun getInteraction(id: String): InteractionResult =
    withContext(Dispatchers.IO) {
      val response = client.newCall(
        Request.Builder().url("$BASE_URL/interactions/$id").header("Accept", "application/json").applyAuth(auth).get().build()
      ).execute()
      response.use {
        val body = response.body?.string() ?: ""
        if (!response.isSuccessful) throw ApiException(response.code, body)
        val obj = JSONObject(body)
        InteractionResult(obj.optString("id",""), obj.optString("status",""), obj.optStringNull("environment_id"), obj.optStringNull("output_text"))
      }
    }

  suspend fun cancelInteraction(id: String) =
    withContext(Dispatchers.IO) {
      val response = client.newCall(
        Request.Builder().url("$BASE_URL/interactions/$id:cancel").header("Content-Type","application/json").applyAuth(auth)
          .post("".toRequestBody(null)).build()
      ).execute()
      response.use { if (!response.isSuccessful) throw ApiException(response.code, response.body?.string() ?: "") }
    }

  suspend fun downloadEnvironment(envId: String, dest: File): File =
    withContext(Dispatchers.IO) {
      val response = client.newCall(
        Request.Builder().url("$BASE_URL/files/environment-$envId:download?alt=media").applyAuth(auth).get().build()
      ).execute()
      response.use {
        if (!response.isSuccessful) throw ApiException(response.code, response.body?.string() ?: "")
        response.body!!.byteStream().use { input -> dest.outputStream().use { output -> input.copyTo(output, 8192) } }
      }
      dest
    }

  private fun buildRequest(req: CreateRequest, stream: Boolean): Request {
    val obj = JSONObject()
    obj.put("agent", req.agent)
    val inputArr = JSONArray()
    for (p in req.input) {
      val pj = JSONObject().put("type", p.type)
      p.text?.let { pj.put("text", it) }
      p.data?.let { pj.put("data", it) }
      p.mimeType?.let { pj.put("mime_type", it) }
      inputArr.put(pj)
    }
    obj.put("input", inputArr)
    obj.put("environment", req.environment)
    req.previousInteractionId?.let { obj.put("previous_interaction_id", it) }
    obj.put("stream", stream)
    obj.put("background", req.background)
    return Request.Builder().url("$BASE_URL/interactions")
      .header("Content-Type", "application/json")
      .header("Accept", if (stream) "text/event-stream" else "application/json")
      .applyAuth(auth)
      .post(obj.toString().toRequestBody("application/json".toMediaType()))
      .build()
  }

  private fun Request.Builder.applyAuth(auth: AuthMode): Request.Builder {
    return when (auth) {
      is AuthMode.ApiKey -> addHeader("x-goog-api-key", auth.key)
      is AuthMode.OAuth -> addHeader("Authorization", "Bearer ${auth.accessToken}")
      AuthMode.None -> this
    }
  }

  private suspend fun dispatch(event: String, data: String, onEvent: suspend (InteractionEvent) -> Unit) {
    if (data.isBlank()) return
    try {
      val obj = JSONObject(data)
      when (event) {
        "interaction.created" -> {
          val inter = obj.optJSONObject("interaction")
          onEvent(InteractionEvent.Created(inter?.optString("id","") ?: "", inter?.optString("status","") ?: ""))
        }
        "interaction.status_update" -> onEvent(InteractionEvent.StatusUpdate(obj.optString("status","")))
        "step.start" -> {
          val step = obj.optJSONObject("step")
          onEvent(InteractionEvent.StepStart(optInt(obj,"index"), step?.optString("type"), step?.optString("id"), step?.optString("name")))
        }
        "step.delta" -> {
          val delta = obj.optJSONObject("delta")
          onEvent(InteractionEvent.StepDelta(optInt(obj,"index"), delta?.optString("type"), delta?.optString("text"), delta?.optString("signature")))
        }
        "step.stop" -> onEvent(InteractionEvent.StepStop(optInt(obj,"index")))
        "interaction.completed" -> {
          val inter = obj.optJSONObject("interaction")
          onEvent(InteractionEvent.Completed(inter?.optString("id","") ?: "", inter?.optString("status","") ?: "", inter?.optStringNull("output_text"), inter?.optStringNull("environment_id")))
        }
      }
    } catch (e: Exception) { onEvent(InteractionEvent.Error("parse: ${e.message}")) }
  }
}


private fun JSONObject.optStringNull(name: String): String? = if (has(name)) getString(name) else null
private fun optInt(obj: JSONObject, name: String): Int {
  try { return obj.optInt(name, -1) } catch (_: Exception) { return -1 }
}

fun defaultClient(): OkHttpClient =
  OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.MINUTES)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()
