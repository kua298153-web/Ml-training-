package com.example.data

import android.content.Context
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class SavedCredentials(
    val serverUrl: String,
    val apiToken: String
)

enum class ReportFormat(val queryValue: String, val extension: String, val mimeType: String) {
    PDF("pdf", "pdf", "application/pdf"),
    JSON("json", "json", "application/json")
}

interface NovartisRepository {
    fun loadCredentials(): SavedCredentials
    fun saveCredentials(serverUrl: String, apiToken: String)
    fun clearCredentials()

    suspend fun checkHealth(serverUrl: String): Result<HealthResponse>
    suspend fun listDatasets(serverUrl: String, token: String): Result<List<DatasetManifest>>
    suspend fun uploadDataset(
        serverUrl: String,
        token: String,
        filename: String,
        bytes: ByteArray
    ): Result<DatasetManifest>

    suspend fun listRuns(serverUrl: String, token: String): Result<List<TrainingRunState>>
    suspend fun getRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState>
    suspend fun createRun(
        serverUrl: String,
        token: String,
        datasetId: String,
        nSplits: Int
    ): Result<TrainingRunState>

    suspend fun pauseRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState>
    suspend fun resumeRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState>
    suspend fun stopRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState>

    suspend fun downloadModelTo(
        serverUrl: String,
        token: String,
        runId: String,
        outputStream: OutputStream
    ): Result<Long>

    suspend fun downloadReportTo(
        serverUrl: String,
        token: String,
        runId: String,
        format: ReportFormat,
        outputStream: OutputStream
    ): Result<Long>
}

class DefaultNovartisRepository(
    context: Context,
    private val apiFactory: (String) -> NovartisApi = { NovartisApi.create(it) }
) : NovartisRepository {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val errorAdapter = NovartisApi.moshi.adapter(ApiErrorPayload::class.java)

    @Volatile private var cachedUrl: String? = null
    @Volatile private var cachedApi: NovartisApi? = null

    private fun apiFor(url: String): NovartisApi {
        val normalized = NovartisApi.normalizeAndValidateUrl(url).getOrThrow()
        val existing = cachedApi
        if (existing != null && cachedUrl == normalized) return existing
        val created = apiFactory(normalized)
        cachedUrl = normalized
        cachedApi = created
        return created
    }

    private fun bearer(token: String): String = "Bearer ${token.trim()}"

    override fun loadCredentials(): SavedCredentials = SavedCredentials(
        serverUrl = prefs.getString(KEY_SERVER_URL, "") ?: "",
        apiToken = prefs.getString(KEY_API_TOKEN, "") ?: ""
    )

    override fun saveCredentials(serverUrl: String, apiToken: String) {
        prefs.edit()
            .putString(KEY_SERVER_URL, serverUrl.trim())
            .putString(KEY_API_TOKEN, apiToken.trim())
            .apply()
    }

    override fun clearCredentials() {
        prefs.edit()
            .remove(KEY_SERVER_URL)
            .remove(KEY_API_TOKEN)
            .apply()
    }

    override suspend fun checkHealth(serverUrl: String): Result<HealthResponse> = safeCall {
        apiFor(serverUrl).health()
    }

    override suspend fun listDatasets(serverUrl: String, token: String): Result<List<DatasetManifest>> =
        safeCall {
            apiFor(serverUrl).listDatasets(bearer(token))
        }

    override suspend fun uploadDataset(
        serverUrl: String,
        token: String,
        filename: String,
        bytes: ByteArray
    ): Result<DatasetManifest> = safeCall {
        val safeName = filename.ifBlank { "dataset.csv" }
        val mediaType = if (safeName.lowercase().endsWith(".zip")) {
            "application/zip"
        } else {
            "text/csv"
        }.toMediaTypeOrNull()
        val body = MultipartBody.Part.createFormData(
            "file",
            safeName,
            bytes.toRequestBody(mediaType)
        )
        apiFor(serverUrl).uploadDataset(bearer(token), body)
    }

    override suspend fun listRuns(serverUrl: String, token: String): Result<List<TrainingRunState>> =
        safeCall {
            apiFor(serverUrl).listRuns(bearer(token))
        }

    override suspend fun getRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> =
        safeCall {
            apiFor(serverUrl).getRun(bearer(token), runId)
        }

    override suspend fun createRun(
        serverUrl: String,
        token: String,
        datasetId: String,
        nSplits: Int
    ): Result<TrainingRunState> = safeCall {
        apiFor(serverUrl).createRun(
            bearer(token),
            CreateRunRequest(datasetId = datasetId, nSplits = nSplits.coerceIn(2, 10))
        )
    }

    override suspend fun pauseRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> =
        safeCall {
            apiFor(serverUrl).pauseRun(bearer(token), runId)
        }

    override suspend fun resumeRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> =
        safeCall {
            apiFor(serverUrl).resumeRun(bearer(token), runId)
        }

    override suspend fun stopRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> =
        safeCall {
            apiFor(serverUrl).stopRun(bearer(token), runId)
        }

    override suspend fun downloadModelTo(
        serverUrl: String,
        token: String,
        runId: String,
        outputStream: OutputStream
    ): Result<Long> = safeCall {
        val body = apiFor(serverUrl).downloadModel(bearer(token), runId)
        body.byteStream().use { input -> copyBytes(input, outputStream) }
    }

    override suspend fun downloadReportTo(
        serverUrl: String,
        token: String,
        runId: String,
        format: ReportFormat,
        outputStream: OutputStream
    ): Result<Long> = safeCall {
        val body = apiFor(serverUrl).downloadReport(bearer(token), runId, format.queryValue)
        body.byteStream().use { input -> copyBytes(input, outputStream) }
    }

    private fun copyBytes(input: InputStream, output: OutputStream): Long {
        output.use { out ->
            val copied = input.copyTo(out)
            out.flush()
            return copied
        }
    }

    private suspend fun <T> safeCall(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (e: HttpException) {
            val message = parseHttpError(e)
            Result.failure(IOException(message, e))
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(IOException("Network error: ${e.message ?: "Unable to reach backend"}", e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseHttpError(e: HttpException): String {
        val rawBody = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
        val parsed = rawBody?.let { runCatching { errorAdapter.fromJson(it)?.detail }.getOrNull() }
        return when {
            !parsed.isNullOrBlank() -> parsed
            e.code() == 401 -> "Unauthorized (401): Check your API Bearer Token."
            e.code() == 404 -> "Not found (404): Verify the server URL and run ID."
            e.code() == 413 -> "File too large (413): Dataset exceeds backend upload limit."
            else -> "Server returned HTTP ${e.code()} ${e.message()}"
        }
    }

    companion object {
        private const val PREFS_NAME = "novartis_ml_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_API_TOKEN = "api_token"
    }
}
