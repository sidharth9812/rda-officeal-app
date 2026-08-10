package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * CloudinaryService handles unsigned image uploads to Cloudinary with
 * bitmap resizing and JPEG compression for efficient storage usage.
 *
 * Only unsigned uploads are performed: the Cloudinary API secret must never be
 * shipped inside the APK, since anything bundled in the app can be extracted
 * and used to forge signed requests against the whole Cloudinary account.
 */
class CloudinaryService(
    val cloudName: String = BuildConfig.CLOUDINARY_CLOUD_NAME,
    val uploadPreset: String = BuildConfig.CLOUDINARY_UPLOAD_PRESET
) {
    private val uploadUrl = "https://api.cloudinary.com/v1_1/$cloudName/image/upload"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Resizes the given bitmap to fit within [maxDimension] x [maxDimension] while preserving aspect ratio,
     * and compresses it to JPEG format with the specified [quality] percentage.
     */
    fun compressAndResizeBitmap(
        bitmap: Bitmap,
        maxDimension: Int = 1280,
        quality: Int = 85
    ): ByteArray {
        val width = bitmap.width
        val height = bitmap.height

        val scaledBitmap = if (width > maxDimension || height > maxDimension) {
            val ratio = width.toFloat() / height.toFloat()
            val newW = if (ratio > 1) maxDimension else (maxDimension * ratio).toInt()
            val newH = if (ratio > 1) (maxDimension / ratio).toInt() else maxDimension
            Bitmap.createScaledBitmap(bitmap, newW, newH, true)
        } else {
            bitmap
        }

        val outputStream = ByteArrayOutputStream()
        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
        return outputStream.toByteArray()
    }

    /**
     * Uploads a raw bitmap to Cloudinary after compressing/resizing it using the
     * unsigned upload preset configured for this app.
     */
    suspend fun uploadBitmap(
        bitmap: Bitmap,
        filename: String = "rda_image_${System.currentTimeMillis()}.jpg",
        onProgress: ((Float) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            onProgress?.invoke(0.2f)

            val compressedBytes = compressAndResizeBitmap(bitmap, maxDimension = 1280, quality = 85)

            onProgress?.invoke(0.5f)

            val unsignedRequestBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("upload_preset", uploadPreset)
                .addFormDataPart(
                    "file",
                    filename,
                    compressedBytes.toRequestBody("image/jpeg".toMediaType())
                )
                .build()

            val unsignedRequest = Request.Builder()
                .url(uploadUrl)
                .post(unsignedRequestBody)
                .build()

            val response = client.newCall(unsignedRequest).execute()
            val responseBodyStr = response.body?.string()
            onProgress?.invoke(0.9f)

            if (response.isSuccessful && !responseBodyStr.isNullOrBlank()) {
                val json = JSONObject(responseBodyStr)
                val secureUrl = json.optString("secure_url")
                if (secureUrl.isNotBlank()) {
                    onProgress?.invoke(1.0f)
                    Log.d("CloudinaryService", "Unsigned upload successful")
                    return@withContext Result.success(secureUrl)
                }
            }

            val serverMsg = if (!responseBodyStr.isNullOrBlank()) {
                try {
                    val errObj = JSONObject(responseBodyStr).optJSONObject("error")
                    errObj?.optString("message") ?: responseBodyStr
                } catch (e: Exception) {
                    responseBodyStr
                }
            } else {
                "HTTP ${response.code}"
            }

            Log.e("CloudinaryService", "Unsigned upload failed: $serverMsg")
            Result.failure(Exception("Cloudinary HTTP ${response.code}: $serverMsg"))
        } catch (e: Exception) {
            Log.e("CloudinaryService", "Upload exception", e)
            Result.failure(Exception(e.localizedMessage ?: "Network/Upload error occurred."))
        }
    }

    /**
     * Reads a Uri from [Context], decodes the bitmap, resizes/compresses it, and uploads it to Cloudinary.
     */
    suspend fun uploadImageFromUri(
        context: Context,
        imageUri: Uri,
        onProgress: ((Float) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            onProgress?.invoke(0.1f)

            val inputStream: InputStream? = context.contentResolver.openInputStream(imageUri)
            val bitmap = BitmapFactory.decodeStream(inputStream)
            inputStream?.close()

            if (bitmap == null) {
                return@withContext Result.failure(Exception("Could not read image data from selected file."))
            }

            uploadBitmap(bitmap, onProgress = onProgress)
        } catch (e: Exception) {
            Log.e("CloudinaryService", "Uri decoding/upload exception", e)
            Result.failure(Exception(e.localizedMessage ?: "File read or upload error occurred."))
        }
    }

    companion object {
        val instance by lazy { CloudinaryService() }
    }
}
