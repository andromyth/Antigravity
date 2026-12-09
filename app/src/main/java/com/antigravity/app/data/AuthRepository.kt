package com.antigravity.app.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions

class AuthRepository(private val context: Context) {
  private val prefs = context.getSharedPreferences("antigravity_settings", Context.MODE_PRIVATE)
  fun setApiKey(key: String) { prefs.edit().putString("auth_mode","API_KEY").putString("api_key",key).apply() }
  fun setGoogleSignedIn(email: String?) { prefs.edit().putString("google_email", email ?: "").apply() }
  fun signOut() { prefs.edit().remove("auth_mode").remove("api_key").remove("google_email").remove("openrouter_api_key").apply() }
  fun getApiKey(): String? = prefs.getString("api_key", null)?.takeIf { it.isNotEmpty() }
  fun googleEmail(): String? = prefs.getString("google_email", null)?.takeIf { it.isNotEmpty() }
  fun setOpenRouterApiKey(key: String) { prefs.edit().putString("openrouter_api_key", key.trim()).apply() }
  fun getOpenRouterApiKey(): String? = prefs.getString("openrouter_api_key", null)?.trim()?.takeIf { it.isNotEmpty() }
  fun clearOpenRouterApiKey() { prefs.edit().remove("openrouter_api_key").apply() }
  fun currentAuth(): AuthMode {
    val key = getApiKey()
    return if (key != null && key.isNotEmpty()) AuthMode.ApiKey(key) else AuthMode.None
  }
  fun signInClient(activity: Activity): GoogleSignInClient {
    val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).requestEmail().build()
    return GoogleSignIn.getClient(activity, options)
  }
  fun parseSignIn(data: Intent?): GoogleSignInAccount? {
    return data?.let {
      try { GoogleSignIn.getSignedInAccountFromIntent(it).result } catch (_: Exception) { null }
    }
  }
}
