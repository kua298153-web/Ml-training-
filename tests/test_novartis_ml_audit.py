"""End-to-end pure-stdlib verification suite for Novartis ML audit fixes.

Tests executed directly with Python 3.11 (synthetic data only):
1. Syntax compilation of all Python backend files
2. Feature-leakage guard preserving ECG/QTc/clinical fields while blocking split/ID/outcome/future cols
3. Zero patient overlap across CV folds and hold-out test split (honoring clean `split`, fixing leaky `split`)
4. Exact equivalence of O(N log N) Fenwick C-index vs brute-force reference with censoring & ties
5. Uno IPCW C-index, IPCW Brier score, IBS, time-dependent AUC, and horizon selection
6. ZIP path traversal, symlink, zip-bomb ratio, empty CSV, and valid multi-CSV archive tests
7. Safe ID validation, workspace path confinement, and SHA-256 checkpoint integrity verification
8. cloudflared pinned SHA-256 verification refusal on unverified digest
"""

import hashlib
import os
import py_compile
import random
import stat
import sys
import tempfile
import time
import unittest
import zipfile

RAW_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw"))
sys.path.insert(0, RAW_DIR)

import novartis_ml_engine as eng  # noqa: E402
import colab_kaggle_launcher as launcher  # noqa: E402


def brute_force_c_index(times, risks, events):
    concordant = 0.0
    permissible = 0.0
    n = len(times)
    for i in range(n):
        if events[i] != 1:
            continue
        for j in range(n):
            if i == j:
                continue
            if times[i] < times[j] or (times[i] == times[j] and events[j] == 0):
                permissible += 1.0
                if risks[i] > risks[j]:
                    concordant += 1.0
                elif risks[i] == risks[j]:
                    concordant += 0.5
    return (concordant / permissible) if permissible > 0 else None


class TestNovartisAuditFixes(unittest.TestCase):

    def test_python_syntax_all_backend_files(self):
        for fname in ("novartis_ml_engine.py", "server.py", "colab_kaggle_launcher.py"):
            path = os.path.join(RAW_DIR, fname)
            py_compile.compile(path, doraise=True)

    def test_leakage_guard_preserves_ecg_and_excludes_leaks(self):
        cols = [
            "USUBJID", "split", "PROGRESS", "PROGRESSDAY", "PFS_EVENT", "OSDAY",
            "CENSORED", "DATE_PROG", "POST_PD_LAB", "FUTURE_SCORE", "DISCONT_REASON",
            "SAMPLE_ID", "SITEID", "BOR", "QTCF", "QTCB", "QTC_DELTA", "QT",
            "RR", "HR", "ECG_BASE_MEAN", "LANDMARK_DAY", "AGE", "SEX", "ECOG", "ARM",
        ]
        kept, excluded = eng.partition_columns_for_modeling(cols, "PROGRESS", "PROGRESSDAY")
        exc_map = {item["column"]: item["reason"] for item in excluded}

        # Every leakage column MUST be excluded
        for col in (
            "USUBJID", "split", "PROGRESS", "PROGRESSDAY", "PFS_EVENT", "OSDAY",
            "CENSORED", "DATE_PROG", "POST_PD_LAB", "FUTURE_SCORE", "DISCONT_REASON",
            "SAMPLE_ID", "SITEID", "BOR",
        ):
            self.assertIn(col, exc_map, f"Leakage column was NOT excluded: {col}")
            self.assertNotIn(col, kept)

        # Every legitimate clinical/ECG predictor MUST be preserved
        for col in ("QTCF", "QTCB", "QTC_DELTA", "QT", "RR", "HR", "ECG_BASE_MEAN", "LANDMARK_DAY", "AGE", "SEX", "ECOG", "ARM"):
            self.assertIn(col, kept, f"Legitimate clinical/ECG column dropped: {col}")

    def test_patient_grouped_cv_zero_overlap_multi_landmark(self):
        groups, events = [], []
        for p in range(60):
            ev = 1 if p % 2 == 0 else 0
            for lm in range(3):  # 3 ECG landmark rows per patient
                groups.append(f"PAT_{p:03d}")
                events.append(ev)

        folds = eng.build_patient_grouped_cv_folds(groups, events, n_splits=5, random_state=42)
        self.assertEqual(len(folds), 5)
        all_val = []
        for f_idx, (tr, va) in enumerate(folds):
            tr_p = {groups[i] for i in tr}
            va_p = {groups[i] for i in va}
            self.assertEqual(len(tr_p & va_p), 0, f"Fold {f_idx} leaked patients!")
            all_val.extend(va)
        self.assertEqual(len(all_val), len(groups))
        self.assertEqual(len(set(all_val)), len(groups))

    def test_holdout_honors_clean_split_and_replaces_leaky_split(self):
        groups = [f"P{p}" for p in range(20) for _ in range(2)]
        events = [1 if p % 2 == 0 else 0 for p in range(20) for _ in range(2)]

        # Clean split (first 16 patients train, last 4 patients test)
        clean_split = ["train" if p < 16 else "test" for p in range(20) for _ in range(2)]
        res_clean = eng.build_patient_grouped_holdout(groups, events, split_values=clean_split, random_state=7)
        self.assertEqual(res_clean["mode"], "provided_split_column")
        self.assertEqual(res_clean["patient_overlap_count"], 0)
        self.assertEqual(len(res_clean["test_indices"]), 8)

        # Leaky split (same patient appears in both train and test!)
        leaky_split = ["train" if idx % 2 == 0 else "test" for idx in range(len(groups))]
        res_fixed = eng.build_patient_grouped_holdout(groups, events, split_values=leaky_split, random_state=7)
        self.assertEqual(res_fixed["mode"], "patient_grouped_holdout")
        self.assertEqual(res_fixed["patient_overlap_count"], 0)
        self.assertIsNotNone(res_fixed["warning"])
        tr_p = {groups[i] for i in res_fixed["train_indices"]}
        te_p = {groups[i] for i in res_fixed["test_indices"]}
        self.assertEqual(len(tr_p & te_p), 0)

    def test_fast_c_index_matches_brute_force_with_ties_and_censoring(self):
        rng = random.Random(123)
        for trial in range(25):
            n = rng.randint(10, 80)
            times = [float(rng.randint(1, 15)) for _ in range(n)]  # heavy time ties
            risks = [float(rng.randint(0, 6)) for _ in range(n)]   # heavy risk ties
            events = [rng.randint(0, 1) for _ in range(n)]
            fast = eng.harrell_c_index_fast(times, risks, events)
            ref = brute_force_c_index(times, risks, events)
            if ref is None:
                self.assertIsNone(fast)
            else:
                self.assertAlmostEqual(fast, ref, places=12, msg=f"Mismatch on trial {trial}")

        # Handles NaN/Inf cleanly without crashing
        val = eng.harrell_c_index_fast([10.0, 20.0, float("nan"), 30.0], [3.0, 2.0, 1.0, 1.0], [1, 0, 1, 0])
        self.assertEqual(val, 1.0)

        # Performance sanity on N=5000
        big_n = 5000
        t_big = [float(rng.randint(1, 1000)) for _ in range(big_n)]
        r_big = [rng.random() for _ in range(big_n)]
        e_big = [rng.randint(0, 1) for _ in range(big_n)]
        t0 = time.monotonic()
        c_big = eng.harrell_c_index_fast(t_big, r_big, e_big)
        dt = time.monotonic() - t0
        self.assertIsNotNone(c_big)
        self.assertLess(dt, 2.0, f"O(N log N) C-index too slow: {dt:.3f}s")

    def test_survival_ipcw_metrics_and_horizons(self):
        tr_t = [30, 60, 90, 120, 150, 180, 240, 300, 365, 420]
        tr_e = [1, 1, 0, 1, 0, 1, 1, 0, 1, 0]
        ev_t = [45, 80, 140, 200, 280, 350]
        ev_e = [1, 1, 0, 1, 0, 1]
        risk = [3.0, 2.5, 1.4, 1.1, 0.5, 0.2]
        surv_180 = [0.15, 0.25, 0.65, 0.72, 0.90, 0.95]

        uno = eng.uno_ipcw_c_index(tr_t, tr_e, ev_t, risk, ev_e, tau=350.0)
        bs = eng.ipcw_brier_score_at(tr_t, tr_e, ev_t, ev_e, surv_180, horizon=180.0)
        auc = eng.ipcw_time_dependent_auc(tr_t, tr_e, ev_t, ev_e, [1.0 - s for s in surv_180], horizon=180.0)
        ibs = eng.integrated_brier_score([90.0, 180.0, 300.0], [0.12, bs, 0.18])
        hz, tau = eng.select_standard_horizons(tr_t, tr_e)

        self.assertIsNotNone(uno)
        self.assertGreater(uno, 0.95)
        self.assertIsNotNone(bs)
        self.assertLess(bs, 0.20)
        self.assertIsNotNone(auc)
        self.assertGreater(auc, 0.95)
        self.assertIsNotNone(ibs)
        self.assertGreaterEqual(len(hz), 2)
        self.assertGreater(tau, 0.0)

    def test_zip_security_guards_and_valid_extraction(self):
        with tempfile.TemporaryDirectory() as td:
            # 1. Path traversal rejected
            trav = os.path.join(td, "trav.zip")
            with zipfile.ZipFile(trav, "w") as zf:
                zf.writestr("../../evil.csv", "PROGRESS,PROGRESSDAY\n1,10\n")
            with self.assertRaises(ValueError):
                eng.validate_zip_archive_safe(trav)

            # 2. Symlink entry rejected
            sym = os.path.join(td, "sym.zip")
            with zipfile.ZipFile(sym, "w") as zf:
                zi = zipfile.ZipInfo("link.csv")
                zi.external_attr = (stat.S_IFLNK | 0o777) << 16
                zf.writestr(zi, "/etc/passwd")
            with self.assertRaises(ValueError):
                eng.validate_zip_archive_safe(sym)

            # 3. Zip-bomb compression ratio rejected
            bomb = os.path.join(td, "bomb.zip")
            with zipfile.ZipFile(bomb, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("zeros.csv", b"0" * (2 * 1024 * 1024))
            with self.assertRaises(ValueError):
                eng.validate_zip_archive_safe(bomb)

            # 4. Valid multi-CSV ZIP extracts largest non-hidden CSV
            good = os.path.join(td, "good.zip")
            with zipfile.ZipFile(good, "w") as zf:
                zf.writestr("__MACOSX/._hidden.csv", "junk")
                zf.writestr("small.csv", "a,b\n1,2\n")
                zf.writestr("nested/cohort.csv", "USUBJID,PROGRESS,PROGRESSDAY\nP1,1,100\nP2,0,200\n")
            out_csv = os.path.join(td, "out.csv")
            name = eng.extract_zip_csv_bounded(good, out_csv)
            self.assertEqual(name, "cohort.csv")
            self.assertTrue(os.path.exists(out_csv))

    def test_id_validation_path_confinement_and_checkpoint_integrity(self):
        with self.assertRaises(ValueError):
            eng.validate_safe_id("../escape", "run_id")
        with self.assertRaises(ValueError):
            eng.validate_safe_id("a/b", "run_id")
        self.assertEqual(eng.validate_safe_id("run_20261223_abcdef", "run_id"), "run_20261223_abcdef")

        with tempfile.TemporaryDirectory() as td:
            ck = os.path.join(td, "ckpt_0001.joblib")
            with open(ck, "wb") as f:
                f.write(b"valid-checkpoint-bytes")
            digest = eng.sha256_file(ck)
            meta = {"file": "ckpt_0001.joblib", "sha256": digest, "dataset_sha256": "ds1", "splits_sha256": "sp1"}
            self.assertEqual(eng.verify_checkpoint_integrity(td, meta, "ds1", "sp1"), os.path.realpath(ck))

            # Tampered checkpoint rejected
            with open(ck, "wb") as f:
                f.write(b"tampered-bytes")
            with self.assertRaises(ValueError):
                eng.verify_checkpoint_integrity(td, meta, "ds1", "sp1")

            # Escaped path rejected
            with self.assertRaises(ValueError):
                eng.verify_path_confined(td, os.path.join(td, "..", "outside.bin"))

            # Split hash mismatch rejected
            with open(ck, "wb") as f:
                f.write(b"valid-checkpoint-bytes")
            with self.assertRaises(ValueError):
                eng.verify_checkpoint_integrity(td, meta, "ds1", "DIFFERENT_SPLIT")

    def test_cloudflared_sha256_enforcement(self):
        with tempfile.TemporaryDirectory() as td:
            bin_path = os.path.join(td, "cloudflared")
            with open(bin_path, "wb") as f:
                f.write(b"fake-binary")
            real_sha = hashlib.sha256(b"fake-binary").hexdigest()

            # Placeholder / invalid SHA refused
            with self.assertRaises(ValueError):
                launcher.verify_file_sha256(bin_path, "verify-or-override-with-official-release-sha256")
            # Wrong SHA refused
            with self.assertRaises(RuntimeError):
                launcher.verify_file_sha256(bin_path, "0" * 64)
            # Exact matching SHA accepted
            self.assertTrue(launcher.verify_file_sha256(bin_path, real_sha))


if __name__ == "__main__":
    unittest.main(verbosity=2)
