package com.universalsync.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AuthException(message: String) : Exception(message)

class SupabaseAuthClient(
    @Volatile var supabaseUrl: String = "",
    @Volatile var publishableKey: String = "",
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    val isConfigured: Boolean
        get() = supabaseUrl.isNotBlank() && publishableKey.isNotBlank()

    suspend fun signUp(email: String, password: String, displayName: String): AuthSession? =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("email", email)
                put("password", password)
                put("data", JSONObject().put("display_name", displayName))
            }
            val respJson = postJson("/auth/v1/signup", body)
            parseSessionOrNull(respJson)
        }

    suspend fun signIn(email: String, password: String): AuthSession =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("email", email)
                put("password", password)
            }
            val respJson = postJson("/auth/v1/token?grant_type=password", body)
            parseSessionOrNull(respJson)
                ?: throw AuthException("Missing session in Supabase login response")
        }

    suspend fun refresh(refreshToken: String): AuthSession =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("refresh_token", refreshToken)
            val respJson = postJson("/auth/v1/token?grant_type=refresh_token", body)
            parseSessionOrNull(respJson)
                ?: throw AuthException("Unable to refresh Supabase session")
        }

    suspend fun resetPassword(email: String) = withContext(Dispatchers.IO) {
        postJson("/auth/v1/recover", JSONObject().put("email", email))
        Unit
    }

    suspend fun signOut(accessToken: String) = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext
        val base = supabaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base/auth/v1/logout")
            .post(ByteArray(0).toRequestBody(null))
            .header("apikey", publishableKey.trim())
            .header("Authorization", "Bearer $accessToken")
            .build()
        runCatching { httpClient.newCall(req).execute().close() }
    }

    private fun postJson(path: String, payload: JSONObject): JSONObject {
        if (!isConfigured) {
            throw AuthException("Configure Supabase URL and Publishable Key in Server Settings first.")
        }
        val base = supabaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base$path")
            .post(payload.toString().toRequestBody(jsonMedia))
            .header("Content-Type", "application/json")
            .header("apikey", publishableKey.trim())
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful) {
                val msg = obj?.optString("msg").takeIf { !it.isNullOrBlank() }
                    ?: obj?.optString("error_description").takeIf { !it.isNullOrBlank() }
                    ?: obj?.optString("message").takeIf { !it.isNullOrBlank() }
                    ?: "Authentication error (${resp.code})"
                throw AuthException(msg)
            }
            return obj ?: JSONObject()
        }
    }

    private fun parseSessionOrNull(obj: JSONObject): AuthSession? {
        val accessToken = obj.optString("access_token")
        val refreshToken = obj.optString("refresh_token")
        val user = obj.optJSONObject("user") ?: return null
        val userId = user.optString("id")
        if (accessToken.isBlank() || userId.isBlank()) return null
        val expiresInSec = obj.optLong("expires_in", 3600L)
        return AuthSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            userId = userId,
            email = user.optString("email"),
            expiresAtEpochMs = System.currentTimeMillis() + expiresInSec * 1000L,
        )
    }
}
