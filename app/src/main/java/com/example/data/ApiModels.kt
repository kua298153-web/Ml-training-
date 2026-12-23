package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val status: String
)

@JsonClass(generateAdapter = true)
data class BackendStatusResponse(
    val status: String,
    val project: String = "Novartis Breast Cancer Progression Prediction",
    @param:Json(name = "has_ml_deps") val hasMlDeps: Boolean = true,
    @param:Json(name = "has_xgboost") val hasXgboost: Boolean = false,
    @param:Json(name = "has_sksurv") val hasSksurv: Boolean = false,
    @param:Json(name = "max_upload_mb") val maxUploadMb: Int = 250,
    @param:Json(name = "has_active_run") val hasActiveRun: Boolean = false,
    @param:Json(name = "workspace_dir") val workspaceDir: String = "private-workspace"
)

@JsonClass(generateAdapter = true)
data class ExcludedColumnInfo(
    val column: String,
    val reason: String
)

@JsonClass(generateAdapter = true)
data class ValidationSummary(
    val valid: Boolean = false,
    @param:Json(name = "total_raw_rows") val totalRawRows: Int = 0,
    @param:Json(name = "valid_rows") val validRows: Int = 0,
    @param:Json(name = "dropped_invalid_target_rows") val droppedInvalidTargetRows: Int = 0,
    @param:Json(name = "n_duplicate_rows_removed") val nDuplicateRowsRemoved: Int = 0,
    @param:Json(name = "n_unique_patients") val nUniquePatients: Int = 0,
    @param:Json(name = "n_samples") val nSamples: Int = 0,
    @param:Json(name = "n_landmarks") val nLandmarks: Int = 1,
    @param:Json(name = "n_events") val nEvents: Int = 0,
    @param:Json(name = "n_censored") val nCensored: Int = 0,
    @param:Json(name = "n_patient_events") val nPatientEvents: Int = 0,
    @param:Json(name = "n_patient_censored") val nPatientCensored: Int = 0,
    @param:Json(name = "patient_id_col") val patientIdCol: String? = null,
    @param:Json(name = "split_col") val splitCol: String? = null,
    @param:Json(name = "landmark_col") val landmarkCol: String? = null,
    @param:Json(name = "sample_col") val sampleCol: String? = null,
    @param:Json(name = "progress_col") val progressCol: String = "PROGRESS",
    @param:Json(name = "progressday_col") val progressdayCol: String = "PROGRESSDAY",
    @param:Json(name = "id_cols") val idCols: List<String> = emptyList(),
    @param:Json(name = "excluded_columns") val excludedColumns: List<ExcludedColumnInfo> = emptyList(),
    @param:Json(name = "n_features") val nFeatures: Int = 0,
    @param:Json(name = "n_numeric_features") val nNumericFeatures: Int = 0,
    @param:Json(name = "n_categorical_features") val nCategoricalFeatures: Int = 0,
    @param:Json(name = "progress_positive_count") val progressPositiveCount: Int = 0,
    @param:Json(name = "progress_negative_count") val progressNegativeCount: Int = 0,
    @param:Json(name = "progress_rate") val progressRate: Double = 0.0,
    @param:Json(name = "patient_progress_rate") val patientProgressRate: Double = 0.0,
    @param:Json(name = "progressday_min") val progressdayMin: Double = 0.0,
    @param:Json(name = "progressday_median") val progressdayMedian: Double = 0.0,
    @param:Json(name = "progressday_max") val progressdayMax: Double = 0.0,
    @param:Json(name = "grouping_warning") val groupingWarning: String? = null,
    @param:Json(name = "clinical_validity_note") val clinicalValidityNote: String? = null
)

@JsonClass(generateAdapter = true)
data class DatasetManifest(
    @param:Json(name = "dataset_id") val datasetId: String,
    @param:Json(name = "original_filename") val originalFilename: String,
    @param:Json(name = "extracted_csv_name") val extractedCsvName: String,
    val sha256: String = "",
    @param:Json(name = "uploaded_at") val uploadedAt: String = "",
    val validation: ValidationSummary = ValidationSummary()
)

@JsonClass(generateAdapter = true)
data class SplitSummary(
    val mode: String = "",
    @param:Json(name = "patient_id_col") val patientIdCol: String = "",
    @param:Json(name = "train_rows") val trainRows: Int = 0,
    @param:Json(name = "train_patients") val trainPatients: Int = 0,
    @param:Json(name = "test_rows") val testRows: Int = 0,
    @param:Json(name = "test_patients") val testPatients: Int = 0,
    @param:Json(name = "patient_overlap_count") val patientOverlapCount: Int = 0,
    @param:Json(name = "n_cv_folds") val nCvFolds: Int = 0,
    @param:Json(name = "standard_horizons_days") val standardHorizonsDays: List<Double> = emptyList(),
    @param:Json(name = "tau_days") val tauDays: Double = 0.0,
    val warning: String? = null
)

@JsonClass(generateAdapter = true)
data class ClassificationMetric(
    val model: String,
    @param:Json(name = "roc_auc") val rocAuc: Double = 0.0,
    @param:Json(name = "pr_auc") val prAuc: Double = 0.0,
    val f1: Double = 0.0,
    @param:Json(name = "balanced_accuracy") val balancedAccuracy: Double = 0.0,
    @param:Json(name = "brier_score") val brierScore: Double = 0.0,
    @param:Json(name = "fold_roc_auc_mean") val foldRocAucMean: Double? = null,
    @param:Json(name = "fold_roc_auc_std") val foldRocAucStd: Double? = null,
    @param:Json(name = "test_roc_auc") val testRocAuc: Double? = null,
    @param:Json(name = "test_pr_auc") val testPrAuc: Double? = null,
    @param:Json(name = "test_brier_score") val testBrierScore: Double? = null,
    @param:Json(name = "test_patient_count") val testPatientCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class SurvivalMetric(
    val model: String,
    @param:Json(name = "c_index") val cIndex: Double = 0.0,
    @param:Json(name = "harrell_c_index") val harrellCIndex: Double? = null,
    @param:Json(name = "ipcw_c_index") val ipcwCIndex: Double? = null,
    @param:Json(name = "patient_level_c_index") val patientLevelCIndex: Double? = null,
    @param:Json(name = "integrated_brier_score") val integratedBrierScore: Double? = null,
    @param:Json(name = "brier_scores_by_horizon") val brierScoresByHorizon: Map<String, Double?> = emptyMap(),
    @param:Json(name = "time_dependent_aucs") val timeDependentAucs: Map<String, Double?> = emptyMap(),
    @param:Json(name = "horizon_days") val horizonDays: List<Double> = emptyList(),
    @param:Json(name = "primary_horizon_days") val primaryHorizonDays: Double? = null,
    @param:Json(name = "event_day_mae") val eventDayMae: Double = 0.0,
    @param:Json(name = "low_risk_tertile_prog_rate") val lowRiskTertileProgRate: Double = 0.0,
    @param:Json(name = "high_risk_tertile_prog_rate") val highRiskTertileProgRate: Double = 0.0,
    @param:Json(name = "low_risk_predicted_prob") val lowRiskPredictedProb: Double? = null,
    @param:Json(name = "high_risk_predicted_prob") val highRiskPredictedProb: Double? = null,
    @param:Json(name = "fold_c_index_mean") val foldCIndexMean: Double? = null,
    @param:Json(name = "fold_c_index_std") val foldCIndexStd: Double? = null,
    val estimand: String? = null
)

@JsonClass(generateAdapter = true)
data class BestModelsSummary(
    @param:Json(name = "best_classifier") val bestClassifier: ClassificationMetric? = null,
    @param:Json(name = "best_survival") val bestSurvival: SurvivalMetric? = null,
    @param:Json(name = "test_survival_metrics") val testSurvivalMetrics: SurvivalMetric? = null,
    @param:Json(name = "bundle_sha256") val bundleSha256: String? = null
)

@JsonClass(generateAdapter = true)
data class CheckpointInfo(
    @param:Json(name = "step_key") val stepKey: String,
    val file: String,
    val sha256: String = "",
    @param:Json(name = "saved_at") val savedAt: String = ""
)

@JsonClass(generateAdapter = true)
data class TrainingRunState(
    @param:Json(name = "run_id") val runId: String,
    @param:Json(name = "dataset_id") val datasetId: String,
    val status: String,
    @param:Json(name = "progress_pct") val progressPct: Double = 0.0,
    @param:Json(name = "current_stage") val currentStage: String = "",
    @param:Json(name = "current_model") val currentModel: String? = null,
    @param:Json(name = "current_fold") val currentFold: String? = null,
    @param:Json(name = "split_summary") val splitSummary: SplitSummary? = null,
    val checkpoints: List<CheckpointInfo> = emptyList(),
    @param:Json(name = "classification_results") val classificationResults: Map<String, ClassificationMetric> = emptyMap(),
    @param:Json(name = "survival_results") val survivalResults: Map<String, SurvivalMetric> = emptyMap(),
    @param:Json(name = "best_models") val bestModels: BestModelsSummary? = null,
    val logs: List<String> = emptyList(),
    val error: String? = null,
    @param:Json(name = "created_at") val createdAt: String = "",
    @param:Json(name = "updated_at") val updatedAt: String = ""
) {
    val isActive: Boolean get() = status == "RUNNING" || status == "QUEUED"
    val canPause: Boolean get() = status == "RUNNING"
    val canResume: Boolean get() = status == "PAUSED" || status == "STOPPED"
    val canStop: Boolean get() = status == "RUNNING" || status == "PAUSED" || status == "QUEUED"
    val isCompleted: Boolean get() = status == "COMPLETED"
}

@JsonClass(generateAdapter = true)
data class CreateRunRequest(
    @param:Json(name = "dataset_id") val datasetId: String,
    @param:Json(name = "n_splits") val nSplits: Int = 5,
    @param:Json(name = "random_state") val randomState: Int = 42
)

@JsonClass(generateAdapter = true)
data class ApiErrorPayload(
    val detail: String? = null
)
