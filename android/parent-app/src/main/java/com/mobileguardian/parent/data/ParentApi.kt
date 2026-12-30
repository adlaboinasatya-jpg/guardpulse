package com.mobileguardian.parent.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ParentApiResult(val ok: Boolean, val code: Int, val body: JSONObject)

object ParentApi {
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun get(baseUrl: String, path: String, token: String): ParentApiResult =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}$path")
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            execute(req)
        }

    suspend fun post(baseUrl: String, path: String, payload: JSONObject, token: String = ""): ParentApiResult =
        withContext(Dispatchers.IO) {
            val b = Request.Builder()
                .url("${baseUrl.trimEnd('/')}$path")
                .post(payload.toString().toRequestBody(JSON_TYPE))
            if (token.isNotBlank()) b.addHeader("Authorization", "Bearer $token")
            execute(b.build())
        }

    /** Downloads protected front/rear security images using parent Bearer token authentication. */
    suspend fun fetchProtectedBitmap(baseUrl: String, path: String, token: String): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("${baseUrl.trimEnd('/')}$path")
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val bytes = resp.body?.bytes() ?: return@withContext null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()
        }

    private fun execute(req: Request): ParentApiResult {
        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("raw", raw) }
                ParentApiResult(resp.isSuccessful, resp.code, json)
            }
        } catch (e: Exception) {
            ParentApiResult(false, 0, JSONObject().put("error", e.message ?: "Network error"))
        }
    }
}
