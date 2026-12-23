package com.example

import com.example.data.BackendStatusResponse
import com.example.data.NovartisApi
import com.example.data.TrainingRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovartisApiUrlValidationTest {

    @Test
    fun `valid https url normalizes trailing slash`() {
        val res = NovartisApi.normalizeAndValidateUrl("https://abc-xyz.trycloudflare.com")
        assertTrue(res.isSuccess)
        assertEquals("https://abc-xyz.trycloudflare.com/", res.getOrThrow())
    }

    @Test
    fun `remote cleartext http url is rejected`() {
        assertTrue(NovartisApi.normalizeAndValidateUrl("http://example.com:8000").isFailure)
    }

    @Test
    fun `embedded credentials and query strings in url are rejected`() {
        assertTrue(NovartisApi.normalizeAndValidateUrl("https://user:pass@example.com").isFailure)
        assertTrue(NovartisApi.normalizeAndValidateUrl("https://example.com?token=abc").isFailure)
        assertTrue(NovartisApi.normalizeAndValidateUrl("https://example.com#frag").isFailure)
    }

    @Test
    fun `local loopback http url is allowed for dev testing`() {
        val res = NovartisApi.normalizeAndValidateUrl("http://10.0.2.2:8000/")
        assertTrue(res.isSuccess)
        assertEquals("http://10.0.2.2:8000/", res.getOrThrow())
    }

    @Test
    fun `empty or malformed url fails`() {
        assertTrue(NovartisApi.normalizeAndValidateUrl("   ").isFailure)
        assertTrue(NovartisApi.normalizeAndValidateUrl("not-a-url").isFailure)
    }

    @Test
    fun `moshi parses hardened backend status and standardized survival run json`() {
        val statusJson = """
            {"status":"ok","project":"Novartis Breast Cancer Progression Prediction","has_ml_deps":true,"has_xgboost":true,"has_sksurv":false,"max_upload_mb":250,"has_active_run":false,"workspace_dir":"private-workspace"}
        """.trimIndent()
        val st = NovartisApi.moshi.adapter(BackendStatusResponse::class.java).fromJson(statusJson)!!
        assertTrue(st.hasXgboost)
        assertFalse(st.hasSksurv)
        assertEquals(250, st.maxUploadMb)

        val runJson = """
            {
              "run_id": "run_20261223_001",
              "dataset_id": "ds_20261223_001",
              "status": "PAUSED",
              "progress_pct": 42.5,
              "current_stage": "Training Survival Models (Standardized Horizons)",
              "split_summary": {
                "mode": "provided_split_column",
                "patient_id_col": "USUBJID",
                "train_rows": 400,
                "train_patients": 120,
                "test_rows": 100,
                "test_patients": 30,
                "patient_overlap_count": 0,
                "n_cv_folds": 5,
                "standard_horizons_days": [90.0, 180.0, 365.0],
                "tau_days": 450.0
              },
              "checkpoints": [
                {"step_key": "prep_done", "file": "ckpt_0001.joblib", "sha256": "deadbeef", "saved_at": "2026-12-23T09:00:00Z"}
              ],
              "survival_results": {
                "CoxPH_Ridge": {
                  "model": "CoxPH_Ridge",
                  "c_index": 0.7392,
                  "harrell_c_index": 0.7392,
                  "ipcw_c_index": 0.7288,
                  "patient_level_c_index": 0.7150,
                  "integrated_brier_score": 0.1642,
                  "time_dependent_aucs": {"90": 0.76, "180": 0.74, "365": 0.72},
                  "event_day_mae": 84.5,
                  "low_risk_tertile_prog_rate": 0.28,
                  "high_risk_tertile_prog_rate": 0.69
                }
              },
              "logs": ["[2026-12-23T09:00:00Z] Paused cleanly."]
            }
        """.trimIndent()

        val parsed = NovartisApi.moshi.adapter(TrainingRunState::class.java).fromJson(runJson)!!
        assertEquals(0, parsed.splitSummary!!.patientOverlapCount)
        assertEquals(120, parsed.splitSummary!!.trainPatients)
        assertEquals(30, parsed.splitSummary!!.testPatients)
        assertEquals(0.7288, parsed.survivalResults["CoxPH_Ridge"]!!.ipcwCIndex!!, 1e-6)
        assertEquals(0.1642, parsed.survivalResults["CoxPH_Ridge"]!!.integratedBrierScore!!, 1e-6)
    }
}
