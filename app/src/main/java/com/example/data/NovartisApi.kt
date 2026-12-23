package com.example.data

import com.example.BuildConfig
import com.squareup.moshi.Moshi
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import java.util.concurrent.TimeUnit

interface NovartisApi {
    @GET("health")
    suspend fun health(): HealthResponse

    @GET("status")
    suspend fun status(
        @Header("Authorization") auth: String
    ): BackendStatusResponse

    @Multipart
    @POST("datasets/upload")
    fun uploadDatasetCall(
        @Header("Authorization") auth: String,
        @Part file: MultipartBody.Part
    ): Call<DatasetManifest>

    @GET("datasets")
    suspend fun listDatasets(
        @Header("Authorization") auth: String
    ): List<DatasetManifest>

    @POST("runs")
    suspend fun createRun(
        @Header("Authorization") auth: String,
        @Body req: CreateRunRequest
    ): TrainingRunState

    @GET("runs")
    suspend fun listRuns(
        @Header("Authorization") auth: String
    ): List<TrainingRunState>

    @GET("runs/{runId}")
    suspend fun getRun(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): TrainingRunState

    @POST("runs/{runId}/start")
    suspend fun startRun(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): TrainingRunState

    @POST("runs/{runId}/pause")
    suspend fun pauseRun(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): TrainingRunState

    @POST("runs/{runId}/resume")
    suspend fun resumeRun(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): TrainingRunState

    @POST("runs/{runId}/stop")
    suspend fun stopRun(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): TrainingRunState

    @Streaming
    @GET("runs/{runId}/download/model")
    suspend fun downloadModel(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String
    ): ResponseBody

    @Streaming
    @GET("runs/{runId}/download/report")
    suspend fun downloadReport(
        @Header("Authorization") auth: String,
        @Path("runId") runId: String,
        @Query("fmt") fmt: String = "pdf"
    ): ResponseBody

    companion object {
        val moshi: Moshi = Moshi.Builder().build()
        private val localHosts = setOf("localhost", "127.0.0.1", "10.0.2.2")

        fun normalizeAndValidateUrl(rawUrl: String): Result<String> {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) {
                return Result.failure(IllegalArgumentException("Server URL cannot be empty."))
            }
            val parsed = trimmed.toHttpUrlOrNull()
                ?: return Result.failure(IllegalArgumentException("Enter a valid URL starting with https://"))
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return Result.failure(IllegalArgumentException("Do not embed credentials inside the server URL."))
            }
            if (!parsed.query.isNullOrEmpty() || !parsed.fragment.isNullOrEmpty()) {
                return Result.failure(IllegalArgumentException("Server URL must not include query strings or fragments."))
            }
            if (parsed.scheme == "http" && parsed.host !in localHosts) {
                return Result.failure(
                    IllegalArgumentException("Remote backend URL must use https:// (e.g., Cloudflare tunnel URL).")
                )
            }
            return Result.success("$trimmed/")
        }

        fun create(baseUrl: String): NovartisApi {
            val normalized = normalizeAndValidateUrl(baseUrl).getOrThrow()
            val builder = OkHttpClient.Builder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(180, TimeUnit.SECONDS)
            if (BuildConfig.DEBUG) {
                val logging = HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader("Authorization")
                }
                builder.addInterceptor(logging)
            }
            return Retrofit.Builder()
                .baseUrl(normalized)
                .client(builder.build())
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(NovartisApi::class.java)
        }
    }
}
