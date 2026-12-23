package com.example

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
        val res = NovartisApi.normalizeAndValidateUrl("http://example.com:8000")
        assertTrue(res.isFailure)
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
    fun `moshi parses python backend run state json`() {
        val json = """
            {
              "run_id": "run_20261223_001",
              "dataset_id": "ds_20261223_001",
              "status": "PAUSED",
              "progress_pct": 42.5,
              "current_stage": "Training Progression Classifiers (PROGRESS)",
              "current_model": "RandomForest_Incremental",
              "current_fold": "2/5",
              "checkpoints": [
                {"step_key": "prep_done", "file": "ckpt_0001.joblib", "saved_at": "2026-12-23T09:00:00Z"}
              ],
              "classification_results": {
                "LogisticRegression_L2": {
                  "model": "LogisticRegression_L2",
                  "roc_auc": 0.7412,
                  "pr_auc": 0.6901,
                  "f1": 0.6800,
                  "balanced_accuracy": 0.6750,
                  "brier_score": 0.2104
                }
              },
              "survival_results": {
                "CoxPH_Ridge": {
                  "model": "CoxPH_Ridge",
                  "c_index": 0.7392,
                  "event_day_mae": 84.5,
                  "low_risk_tertile_prog_rate": 0.28,
                  "high_risk_tertile_prog_rate": 0.69
                }
              },
              "logs": ["[2026-12-23T09:00:00Z] Paused cleanly."],
              "created_at": "2026-12-23T08:55:00Z",
              "updated_at": "2026-12-23T09:00:00Z"
            }
        """.trimIndent()

        val adapter = NovartisApi.moshi.adapter(TrainingRunState::class.java)
        val parsed = adapter.fromJson(json)!!
        assertEquals("run_20261223_001", parsed.runId)
        assertEquals("PAUSED", parsed.status)
        assertTrue(parsed.canResume)
        assertFalse(parsed.canPause)
        assertTrue(parsed.canStop)
        assertEquals(1, parsed.checkpoints.size)
        assertEquals(0.7412, parsed.classificationResults["LogisticRegression_L2"]!!.rocAuc, 1e-6)
        assertEquals(0.7392, parsed.survivalResults["CoxPH_Ridge"]!!.cIndex, 1e-6)
    }
}
