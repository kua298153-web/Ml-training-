package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.BackendStatusResponse
import com.example.data.DatasetManifest
import com.example.data.DefaultNovartisRepository
import com.example.data.NovartisApi
import com.example.data.NovartisRepository
import com.example.data.ReportFormat
import com.example.data.TrainingRunState
import com.example.data.UploadHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

enum class AppDestination {
    TRAIN,
    DATASET,
    RESULTS,
    BACKEND
}

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val status: BackendStatusResponse) : ConnectionState
    data class Error(val message: String) : ConnectionState
}

data class UploadProgressState(
    val filename: String,
    val bytesSent: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesSent.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class FeedbackBanner(
    val message: String,
    val isError: Boolean = false
)

data class TrainingUiState(
    val selectedTab: AppDestination = AppDestination.TRAIN,
    val serverUrl: String = "",
    val apiToken: String = "",
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val datasets: List<DatasetManifest> = emptyList(),
    val selectedDataset: DatasetManifest? = null,
    val runs: List<TrainingRunState> = emptyList(),
    val activeRun: TrainingRunState? = null,
    val cvFolds: Int = 5,
    val isBusy: Boolean = false,
    val busyMessage: String? = null,
    val uploadProgress: UploadProgressState? = null,
    val feedbackBanner: FeedbackBanner? = null,
    val urlError: String? = null,
    val tokenError: String? = null
) {
    val isConnected: Boolean get() = connectionState is ConnectionState.Connected
}

class TrainingViewModel(
    app: Application,
    private val repository: NovartisRepository = DefaultNovartisRepository(app),
    private val pollIntervalMs: Long = 2000L
) : AndroidViewModel(app) {

    private val _uiState = MutableStateFlow(
        repository.loadCredentials().let { creds ->
            TrainingUiState(serverUrl = creds.serverUrl, apiToken = creds.apiToken)
        }
    )
    val uiState: StateFlow<TrainingUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var uploadJob: Job? = null
    private var activeUploadHandle: UploadHandle? = null

    fun selectTab(destination: AppDestination) {
        _uiState.update { it.copy(selectedTab = destination) }
    }

    fun updateServerUrl(value: String) {
        _uiState.update { it.copy(serverUrl = value, urlError = null) }
    }

    fun updateApiToken(value: String) {
        _uiState.update { it.copy(apiToken = value, tokenError = null) }
    }

    fun updateCvFolds(folds: Int) {
        _uiState.update { it.copy(cvFolds = folds.coerceIn(2, 10)) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(feedbackBanner = null) }
    }

    fun showInfo(message: String) {
        _uiState.update { it.copy(feedbackBanner = FeedbackBanner(message, isError = false)) }
    }

    fun selectDataset(dataset: DatasetManifest) {
        _uiState.update { it.copy(selectedDataset = dataset) }
    }

    fun selectRun(run: TrainingRunState, jumpToTrain: Boolean = false) {
        _uiState.update {
            it.copy(
                activeRun = run,
                selectedTab = if (jumpToTrain) AppDestination.TRAIN else it.selectedTab
            )
        }
        if (run.isActive && _uiState.value.isConnected) {
            startPolling(run.runId)
        } else {
            stopPolling()
        }
    }

    fun connect(url: String = _uiState.value.serverUrl, token: String = _uiState.value.apiToken) {
        val urlResult = NovartisApi.normalizeAndValidateUrl(url)
        val trimmedToken = token.trim()

        var hasInputError = false
        if (urlResult.isFailure) {
            _uiState.update {
                it.copy(urlError = urlResult.exceptionOrNull()?.message ?: "Invalid server URL.")
            }
            hasInputError = true
        }
        if (trimmedToken.isEmpty()) {
            _uiState.update {
                it.copy(tokenError = "Enter the API token from your Colab or Kaggle launcher.")
            }
            hasInputError = true
        }
        if (hasInputError) return

        val normalizedUrl = url.trim().trimEnd('/')
        repository.saveCredentials(normalizedUrl, trimmedToken)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    serverUrl = normalizedUrl,
                    apiToken = trimmedToken,
                    connectionState = ConnectionState.Connecting,
                    feedbackBanner = null,
                    urlError = null,
                    tokenError = null
                )
            }
            // Minimal liveness probe first
            val healthRes = repository.checkHealth(normalizedUrl)
            healthRes.fold(
                onSuccess = {
                    // Fetch capabilities & verify Bearer token via authenticated /status
                    val statusRes = repository.getBackendStatus(normalizedUrl, trimmedToken)
                    statusRes.fold(
                        onSuccess = { backendStatus ->
                            val dsList = repository.listDatasets(normalizedUrl, trimmedToken).getOrDefault(emptyList())
                            val runList = repository.listRuns(normalizedUrl, trimmedToken).getOrDefault(emptyList())
                            val nextActive = _uiState.value.activeRun?.let { cur ->
                                runList.find { it.runId == cur.runId }
                            } ?: runList.firstOrNull()
                            val nextDs = _uiState.value.selectedDataset?.let { cur ->
                                dsList.find { it.datasetId == cur.datasetId }
                            } ?: dsList.firstOrNull()

                            _uiState.update {
                                it.copy(
                                    connectionState = ConnectionState.Connected(backendStatus),
                                    datasets = dsList,
                                    selectedDataset = nextDs,
                                    runs = runList,
                                    activeRun = nextActive,
                                    feedbackBanner = FeedbackBanner("Connected securely to Python ML backend.")
                                )
                            }
                            if (nextActive != null && nextActive.isActive) {
                                startPolling(nextActive.runId)
                            }
                        },
                        onFailure = { authErr ->
                            val msg = authErr.message ?: "Authentication failed."
                            _uiState.update {
                                it.copy(
                                    connectionState = ConnectionState.Error(msg),
                                    feedbackBanner = FeedbackBanner(msg, isError = true)
                                )
                            }
                        }
                    )
                },
                onFailure = { err ->
                    val msg = err.message ?: "Unable to connect to backend."
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.Error(msg),
                            feedbackBanner = FeedbackBanner(msg, isError = true)
                        )
                    }
                }
            )
        }
    }

    fun disconnect() {
        cancelUpload()
        stopPolling()
        repository.clearCredentials()
        _uiState.update { TrainingUiState(selectedTab = it.selectedTab) }
    }

    fun refreshLists(silent: Boolean = false) {
        val state = _uiState.value
        if (!state.isConnected) return
        viewModelScope.launch {
            if (!silent) {
                _uiState.update { it.copy(isBusy = true, busyMessage = "Syncing with backend…") }
            }
            val dsRes = repository.listDatasets(state.serverUrl, state.apiToken)
            val runsRes = repository.listRuns(state.serverUrl, state.apiToken)
            _uiState.update { cur ->
                val dsList = dsRes.getOrDefault(cur.datasets)
                val runList = runsRes.getOrDefault(cur.runs)
                val nextDs = cur.selectedDataset?.let { sel ->
                    dsList.find { it.datasetId == sel.datasetId }
                } ?: dsList.firstOrNull()
                val nextRun = cur.activeRun?.let { sel ->
                    runList.find { it.runId == sel.runId }
                } ?: runList.firstOrNull()

                val err = dsRes.exceptionOrNull() ?: runsRes.exceptionOrNull()
                cur.copy(
                    datasets = dsList,
                    selectedDataset = nextDs,
                    runs = runList,
                    activeRun = nextRun,
                    isBusy = false,
                    busyMessage = null,
                    feedbackBanner = if (err != null && !silent) {
                        FeedbackBanner(err.message ?: "Refresh failed.", isError = true)
                    } else cur.feedbackBanner
                )
            }
        }
    }

    fun uploadDataset(uri: Uri) {
        val state = _uiState.value
        if (!state.isConnected) {
            _uiState.update {
                it.copy(
                    selectedTab = AppDestination.BACKEND,
                    feedbackBanner = FeedbackBanner(
                        "Connect to your Colab or Kaggle backend first.",
                        isError = true
                    )
                )
            }
            return
        }
        cancelUpload()
        uploadJob = viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val (filename, sizeBytes) = withContext(Dispatchers.IO) {
                var name = "dataset.csv"
                var size = -1L
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                    }
                }
                name to size
            }

            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "Streaming $filename…",
                    uploadProgress = UploadProgressState(filename, 0L, sizeBytes),
                    feedbackBanner = null
                )
            }

            val res = repository.uploadDatasetStream(
                serverUrl = state.serverUrl,
                token = state.apiToken,
                contentResolver = resolver,
                uri = uri,
                filename = filename,
                sizeBytes = sizeBytes,
                onHandleReady = { handle -> activeUploadHandle = handle },
                onProgress = { sent, total ->
                    _uiState.update { cur ->
                        cur.copy(uploadProgress = UploadProgressState(filename, sent, total))
                    }
                }
            )
            activeUploadHandle = null

            res.fold(
                onSuccess = { manifest ->
                    _uiState.update {
                        it.copy(
                            selectedDataset = manifest,
                            datasets = listOf(manifest) + it.datasets.filterNot { d ->
                                d.datasetId == manifest.datasetId
                            },
                            isBusy = false,
                            busyMessage = null,
                            uploadProgress = null,
                            feedbackBanner = FeedbackBanner(
                                "Validated ${manifest.validation.nUniquePatients} patients / ${manifest.validation.validRows} rows (${manifest.datasetId})."
                            )
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyMessage = null,
                            uploadProgress = null,
                            feedbackBanner = FeedbackBanner(
                                err.message ?: "Dataset upload or validation failed.",
                                isError = true
                            )
                        )
                    }
                }
            )
        }
    }

    fun cancelUpload() {
        activeUploadHandle?.cancel()
        activeUploadHandle = null
        uploadJob?.cancel()
        uploadJob = null
        if (_uiState.value.uploadProgress != null) {
            _uiState.update {
                it.copy(
                    isBusy = false,
                    busyMessage = null,
                    uploadProgress = null,
                    feedbackBanner = FeedbackBanner("Upload cancelled.")
                )
            }
        }
    }

    fun startNewTraining() {
        val state = _uiState.value
        val ds = state.selectedDataset ?: run {
            _uiState.update {
                it.copy(
                    selectedTab = AppDestination.DATASET,
                    feedbackBanner = FeedbackBanner("Upload or select a validated dataset first.", isError = true)
                )
            }
            return
        }
        if (!state.isConnected) {
            _uiState.update {
                it.copy(
                    selectedTab = AppDestination.BACKEND,
                    feedbackBanner = FeedbackBanner("Connect to your Python backend first.", isError = true)
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(isBusy = true, busyMessage = "Starting patient-grouped training run…", feedbackBanner = null)
            }
            val res = repository.createRun(state.serverUrl, state.apiToken, ds.datasetId, state.cvFolds)
            res.fold(
                onSuccess = { runState ->
                    _uiState.update {
                        it.copy(
                            activeRun = runState,
                            runs = listOf(runState) + it.runs.filterNot { r -> r.runId == runState.runId },
                            isBusy = false,
                            busyMessage = null,
                            feedbackBanner = FeedbackBanner("Started run ${runState.runId}.")
                        )
                    }
                    startPolling(runState.runId)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyMessage = null,
                            feedbackBanner = FeedbackBanner(err.message ?: "Failed to start training.", isError = true)
                        )
                    }
                }
            )
        }
    }

    fun pauseActiveRun() = runControl("Pausing at next safe checkpoint…") { url, token, id ->
        repository.pauseRun(url, token, id)
    }

    fun resumeActiveRun() = runControl("Resuming from verified checkpoint…", startPoll = true) { url, token, id ->
        repository.resumeRun(url, token, id)
    }

    fun stopActiveRun() = runControl("Stopping and preserving checkpoints…") { url, token, id ->
        repository.stopRun(url, token, id)
    }

    private fun runControl(
        busyMsg: String,
        startPoll: Boolean = false,
        action: suspend (String, String, String) -> Result<TrainingRunState>
    ) {
        val state = _uiState.value
        val runId = state.activeRun?.runId ?: return
        if (!state.isConnected) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = busyMsg) }
            val res = action(state.serverUrl, state.apiToken, runId)
            res.fold(
                onSuccess = { updated ->
                    _uiState.update {
                        it.copy(
                            activeRun = updated,
                            runs = it.runs.map { r -> if (r.runId == updated.runId) updated else r },
                            isBusy = false,
                            busyMessage = null,
                            feedbackBanner = FeedbackBanner("Run status: ${updated.status}")
                        )
                    }
                    if (startPoll || updated.isActive) startPolling(updated.runId) else stopPolling()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyMessage = null,
                            feedbackBanner = FeedbackBanner(err.message ?: "Control action failed.", isError = true)
                        )
                    }
                }
            )
        }
    }

    fun saveModelTo(targetUri: Uri) {
        val state = _uiState.value
        val runId = state.activeRun?.runId ?: return
        if (!state.isConnected) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = "Downloading best model bundle…") }
            val res = withContext(Dispatchers.IO) {
                val out = getApplication<Application>().contentResolver.openOutputStream(targetUri)
                    ?: return@withContext Result.failure<Long>(IllegalStateException("Cannot open destination file."))
                repository.downloadModelTo(state.serverUrl, state.apiToken, runId, out)
            }
            handleDownloadResult(res, "Best model bundle (.joblib) saved.")
        }
    }

    fun saveReportTo(targetUri: Uri, format: ReportFormat) {
        val state = _uiState.value
        val runId = state.activeRun?.runId ?: return
        if (!state.isConnected) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = "Downloading ${format.name} report…") }
            val res = withContext(Dispatchers.IO) {
                val out = getApplication<Application>().contentResolver.openOutputStream(targetUri)
                    ?: return@withContext Result.failure<Long>(IllegalStateException("Cannot open destination file."))
                repository.downloadReportTo(state.serverUrl, state.apiToken, runId, format, out)
            }
            handleDownloadResult(res, "Validation report (${format.name}) saved.")
        }
    }

    fun saveRawScriptTo(targetUri: Uri, content: String, label: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val out = getApplication<Application>().contentResolver.openOutputStream(targetUri)
                        ?: throw IllegalStateException("Cannot open destination file.")
                    out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                }
            }
            res.fold(
                onSuccess = { _uiState.update { it.copy(feedbackBanner = FeedbackBanner("Saved $label.")) } },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(feedbackBanner = FeedbackBanner(err.message ?: "Failed to save $label.", isError = true))
                    }
                }
            )
        }
    }

    private fun handleDownloadResult(res: Result<Long>, successMsg: String) {
        res.fold(
            onSuccess = { bytes ->
                val kb = (bytes / 1024L).coerceAtLeast(1L)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = null,
                        feedbackBanner = FeedbackBanner("$successMsg ($kb KB)")
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyMessage = null,
                        feedbackBanner = FeedbackBanner(err.message ?: "Download failed.", isError = true)
                    )
                }
            }
        )
    }

    private fun startPolling(runId: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                val state = _uiState.value
                if (!state.isConnected) break
                val res = repository.getRun(state.serverUrl, state.apiToken, runId)
                res.onSuccess { updated ->
                    _uiState.update { cur ->
                        cur.copy(
                            activeRun = if (cur.activeRun?.runId == updated.runId) updated else cur.activeRun,
                            runs = cur.runs.map { if (it.runId == updated.runId) updated else it }
                        )
                    }
                    if (!updated.isActive) {
                        refreshLists(silent = true)
                        return@launch
                    }
                }
                delay(pollIntervalMs)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    override fun onCleared() {
        cancelUpload()
        stopPolling()
        super.onCleared()
    }

    class Factory(
        private val app: Application,
        private val repository: NovartisRepository = DefaultNovartisRepository(app)
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return TrainingViewModel(app, repository) as T
        }
    }
}
