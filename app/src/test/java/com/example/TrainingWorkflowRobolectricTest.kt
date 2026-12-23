package com.example

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.BackendStatusResponse
import com.example.data.BestModelsSummary
import com.example.data.CheckpointInfo
import com.example.data.ClassificationMetric
import com.example.data.DatasetManifest
import com.example.data.HealthResponse
import com.example.data.NovartisRepository
import com.example.data.ReportFormat
import com.example.data.SavedCredentials
import com.example.data.SplitSummary
import com.example.data.SurvivalMetric
import com.example.data.TrainingRunState
import com.example.data.UploadHandle
import com.example.data.ValidationSummary
import com.example.ui.ConnectionState
import com.example.ui.TrainingViewModel
import com.example.ui.theme.NovartisMLTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.OutputStream

private class FakeNovartisRepository : NovartisRepository {
    var saved = SavedCredentials("", "")
    val sampleDataset = DatasetManifest(
        datasetId = "ds_test_001",
        originalFilename = "cohort.zip",
        extractedCsvName = "novartis_bc.csv",
        sha256 = "abcdef1234567890abcdef",
        uploadedAt = "2026-12-23T09:00:00Z",
        validation = ValidationSummary(
            valid = true,
            totalRawRows = 225,
            validRows = 220,
            droppedInvalidTargetRows = 5,
            nUniquePatients = 80,
            nSamples = 220,
            nLandmarks = 3,
            nEvents = 101,
            nCensored = 119,
            nPatientEvents = 36,
            nPatientCensored = 44,
            patientIdCol = "USUBJID",
            splitCol = "split",
            nFeatures = 14,
            nNumericFeatures = 10,
            nCategoricalFeatures = 4,
            progressPositiveCount = 101,
            progressNegativeCount = 119,
            progressRate = 0.4591,
            patientProgressRate = 0.45,
            progressdayMin = 12.0,
            progressdayMedian = 285.0,
            progressdayMax = 940.0
        )
    )
    var currentRun = TrainingRunState(
        runId = "run_test_001",
        datasetId = "ds_test_001",
        status = "RUNNING",
        progressPct = 35.0,
        currentStage = "Training Progression Classifiers (Patient-Grouped CV)",
        currentModel = "RandomForest_Incremental",
        currentFold = "2/5",
        splitSummary = SplitSummary(
            mode = "provided_split_column",
            patientIdCol = "USUBJID",
            trainRows = 176,
            trainPatients = 64,
            testRows = 44,
            testPatients = 16,
            patientOverlapCount = 0,
            nCvFolds = 5,
            standardHorizonsDays = listOf(90.0, 180.0, 365.0),
            tauDays = 500.0
        ),
        checkpoints = listOf(CheckpointInfo("prep_done", "ckpt_0001.joblib", sha256 = "abc123")),
        logs = listOf("[09:01] Started run_test_001")
    )

    override fun loadCredentials() = saved
    override fun saveCredentials(serverUrl: String, apiToken: String) {
        saved = SavedCredentials(serverUrl, apiToken)
    }
    override fun clearCredentials() {
        saved = SavedCredentials("", "")
    }
    override suspend fun checkHealth(serverUrl: String) = Result.success(HealthResponse("ok"))
    override suspend fun getBackendStatus(serverUrl: String, token: String) = Result.success(
        BackendStatusResponse(
            status = "ok",
            hasXgboost = true,
            hasSksurv = false,
            maxUploadMb = 250
        )
    )
    override suspend fun listDatasets(serverUrl: String, token: String) = Result.success(listOf(sampleDataset))
    override suspend fun uploadDatasetStream(
        serverUrl: String,
        token: String,
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        sizeBytes: Long,
        onHandleReady: (UploadHandle) -> Unit,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit
    ): Result<DatasetManifest> {
        onProgress(sizeBytes, sizeBytes)
        return Result.success(sampleDataset)
    }
    override suspend fun listRuns(serverUrl: String, token: String) = Result.success(listOf(currentRun))
    override suspend fun getRun(serverUrl: String, token: String, runId: String) = Result.success(currentRun)
    override suspend fun createRun(serverUrl: String, token: String, datasetId: String, nSplits: Int): Result<TrainingRunState> {
        currentRun = currentRun.copy(status = "RUNNING", progressPct = 10.0)
        return Result.success(currentRun)
    }
    override suspend fun pauseRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> {
        currentRun = currentRun.copy(
            status = "PAUSED",
            progressPct = 40.0,
            checkpoints = currentRun.checkpoints + CheckpointInfo("fold_clf_rf_f1", "ckpt_0002.joblib", sha256 = "def456")
        )
        return Result.success(currentRun)
    }
    override suspend fun resumeRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> {
        val bestClf = ClassificationMetric("LogisticRegression_L2", rocAuc = 0.76, prAuc = 0.71, f1 = 0.69, balancedAccuracy = 0.68, brierScore = 0.19, testRocAuc = 0.74, testPatientCount = 16)
        val bestSurv = SurvivalMetric("CoxPH_Ridge", cIndex = 0.74, harrellCIndex = 0.74, ipcwCIndex = 0.72, integratedBrierScore = 0.17, eventDayMae = 80.2, lowRiskTertileProgRate = 0.25, highRiskTertileProgRate = 0.72)
        currentRun = currentRun.copy(
            status = "COMPLETED",
            progressPct = 100.0,
            classificationResults = mapOf(bestClf.model to bestClf),
            survivalResults = mapOf(bestSurv.model to bestSurv),
            bestModels = BestModelsSummary(bestClf, bestSurv, bestSurv, "sha256bundle")
        )
        return Result.success(currentRun)
    }
    override suspend fun stopRun(serverUrl: String, token: String, runId: String): Result<TrainingRunState> {
        currentRun = currentRun.copy(status = "STOPPED")
        return Result.success(currentRun)
    }
    override suspend fun downloadModelTo(serverUrl: String, token: String, runId: String, outputStream: OutputStream) =
        Result.success(4096L)
    override suspend fun downloadReportTo(serverUrl: String, token: String, runId: String, format: ReportFormat, outputStream: OutputStream) =
        Result.success(2048L)
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrainingWorkflowRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var app: Application

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `invalid url and empty token report inline validation errors`() = runTest {
        val vm = TrainingViewModel(app, FakeNovartisRepository(), pollIntervalMs = 60_000L)
        vm.connect("http://insecure.example.com", "")
        val state = vm.uiState.value
        assertNotNull(state.urlError)
        assertNotNull(state.tokenError)
        assertTrue(state.connectionState is ConnectionState.Disconnected)
    }

    @Test
    fun `connect pause resume and checkpoint recovery workflow`() = runTest {
        val repo = FakeNovartisRepository()
        val vm = TrainingViewModel(app, repo, pollIntervalMs = 60_000L)

        vm.connect("https://novartis-demo.trycloudflare.com", "strong-secret-token-123456")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isConnected)
        assertEquals(80, vm.uiState.value.selectedDataset?.validation?.nUniquePatients)
        assertEquals(0, vm.uiState.value.activeRun?.splitSummary?.patientOverlapCount)

        vm.pauseActiveRun()
        advanceUntilIdle()
        assertEquals("PAUSED", vm.uiState.value.activeRun?.status)
        assertEquals(2, vm.uiState.value.activeRun?.checkpoints?.size)

        vm.resumeActiveRun()
        advanceUntilIdle()
        assertEquals("COMPLETED", vm.uiState.value.activeRun?.status)
        assertEquals(0.72, vm.uiState.value.activeRun?.bestModels?.bestSurvival?.ipcwCIndex ?: 0.0, 0.001)
    }

    @Test
    fun `main app renders title and switches tabs cleanly`() {
        val vm = TrainingViewModel(app, FakeNovartisRepository(), pollIntervalMs = 60_000L)
        composeRule.setContent {
            NovartisMLTheme {
                NovartisMLManagerApp(viewModel = vm)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Novartis ML Training").assertIsDisplayed()
        composeRule.onNodeWithTag("cv_folds_value").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_dataset").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("upload_dataset_button").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_results").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No Training Results Yet").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_backend").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("connect_button").assertIsDisplayed()
    }
}
