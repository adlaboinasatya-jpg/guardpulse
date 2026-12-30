package com.mobileguardian.user.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ApiResult(val ok: Boolean, val code: Int, val body: JSONObject)

object GuardianApi {
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun get(baseUrl: String, path: String, token: String = ""): ApiResult =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url("${baseUrl.trimEnd('/')}$path").get()
            if (token.isNotBlank()) builder.addHeader("Authorization", "Bearer $token")
            execute(builder.build())
        }

    suspend fun post(baseUrl: String, path: String, payload: JSONObject, token: String = ""): ApiResult =
        withContext(Dispatchers.IO) {
            val body = payload.toString().toRequestBody(JSON_TYPE)
            val builder = Request.Builder().url("${baseUrl.trimEnd('/')}$path").post(body)
            if (token.isNotBlank()) builder.addHeader("Authorization", "Bearer $token")
            execute(builder.build())
        }

    private fun execute(req: Request): ApiResult {
        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("raw", raw) }
                ApiResult(resp.isSuccessful, resp.code, json)
            }
        } catch (e: Exception) {
            ApiResult(false, 0, JSONObject().put("error", e.message ?: "Network error"))
        }
    }
}
