package com.example.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import retrofit2.Call
import retrofit2.HttpException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

data class SavedCredentials(
    val serverUrl: String,
    val apiToken: String
)

enum class ReportFormat(val queryValue: String, val extension: String, val mimeType: String) {
    PDF("pdf", "pdf", "application/pdf"),
    JSON("json", "json", "application/json")
}

interface UploadHandle {
    fun cancel()
}

interface NovartisRepository {
    fun loadCredentials(): SavedCredentials
    fun saveCredentials(serverUrl: String, apiToken: String)
    fun clearCredentials()

    suspend fun checkHealth(serverUrl: String): Result<HealthResponse>
    suspend fun getBackendStatus(serverUrl: String, token: String): Result<BackendStatusResponse>
    suspend fun listDatasets(serverUrl: String, token: String): Result<List<DatasetManifest>>
    suspend fun uploadDatasetStream(
        serverUrl: String,
        token: String,
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        sizeBytes: Long,
        onHandleReady: (UploadHandle) -> Unit,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit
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
    private val credentialStore: CredentialStore = KeystoreCredentialStore(context),
    private val apiFactory: (String) -> NovartisApi = { NovartisApi.create(it) }
) : NovartisRepository {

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

    override fun loadCredentials(): SavedCredentials = credentialStore.load()

    override fun saveCredentials(serverUrl: String, apiToken: String) {
        credentialStore.save(serverUrl, apiToken)
    }

    override fun clearCredentials() {
        credentialStore.clear()
    }

    override suspend fun checkHealth(serverUrl: String): Result<HealthResponse> = safeCall {
        apiFor(serverUrl).health()
    }

    override suspend fun getBackendStatus(serverUrl: String, token: String): Result<BackendStatusResponse> =
        safeCall {
            apiFor(serverUrl).status(bearer(token))
        }

    override suspend fun listDatasets(serverUrl: String, token: String): Result<List<DatasetManifest>> =
        safeCall {
            apiFor(serverUrl).listDatasets(bearer(token))
        }

    override suspend fun uploadDatasetStream(
        serverUrl: String,
        token: String,
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        sizeBytes: Long,
        onHandleReady: (UploadHandle) -> Unit,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit
    ): Result<DatasetManifest> = withContext(Dispatchers.IO) {
        safeCall {
            val safeName = filename.ifBlank { "dataset.csv" }
            val mediaType = if (safeName.lowercase().endsWith(".zip")) {
                "application/zip"
            } else {
                "text/csv"
            }.toMediaTypeOrNull()

            val cancelled = AtomicBoolean(false)
            val requestBody = StreamingUriRequestBody(
                contentResolver = contentResolver,
                uri = uri,
                mediaType = mediaType,
                totalBytesHint = sizeBytes,
                isCancelled = { cancelled.get() },
                onProgress = onProgress
            )
            val part = MultipartBody.Part.createFormData("file", safeName, requestBody)
            val call: Call<DatasetManifest> = apiFor(serverUrl).uploadDatasetCall(bearer(token), part)
            onHandleReady(object : UploadHandle {
                override fun cancel() {
                    cancelled.set(true)
                    call.cancel()
                }
            })
            val response = call.execute()
            if (!response.isSuccessful) {
                throw HttpException(response)
            }
            response.body() ?: throw IOException("Empty response from backend after upload.")
        }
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
            Result.failure(IOException(parseHttpError(e), e))
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(IOException(e.message ?: "Network error reaching backend", e))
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
            e.code() == 409 -> "Conflict (409): Another training run is already active."
            e.code() == 413 -> "File too large (413): Dataset exceeds backend upload limit."
            e.code() == 429 -> "Too many failed auth attempts (429). Wait 60 seconds."
            else -> "Server returned HTTP ${e.code()}"
        }
    }
}
