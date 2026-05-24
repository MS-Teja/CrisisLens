package com.crisislens.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class ClientEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun analyzeImage(context: Context, imageUri: Uri, serverIp: String): AnalysisResult = withContext(Dispatchers.IO) {
        try {
            // Copy URI to a temporary file
            val tempFile = File(context.cacheDir, "temp_image.jpg")
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            val requestBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "image", tempFile.name,
                    tempFile.asRequestBody("image/jpeg".toMediaType())
                )
                .build()

            val url = "http://$serverIp:8000/compress"
            val request = Request.Builder()
                .url(url)
                .post(requestBody)
                .build()

            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                return@withContext AnalysisResult.Error("HTTP Error: ${response.code}")
            }

            val responseBody = response.body?.string() ?: return@withContext AnalysisResult.Error("Empty response")
            val jsonObject = JSONObject(responseBody)
            
            if (jsonObject.has("error")) {
                return@withContext AnalysisResult.Error(jsonObject.getString("error"))
            }

            val payload = jsonObject.getString("payload")
            val bytes = jsonObject.getInt("bytes")

            AnalysisResult.Success(payload, bytes)
        } catch (e: Exception) {
            AnalysisResult.Error(e.message ?: "Unknown error occurred")
        }
    }
}

sealed class AnalysisResult {
    data class Success(val payload: String, val bytes: Int) : AnalysisResult()
    data class Error(val message: String) : AnalysisResult()
}
