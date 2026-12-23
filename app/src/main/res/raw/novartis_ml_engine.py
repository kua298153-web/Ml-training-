"""Novartis Breast Cancer Progression Prediction ML Training Engine.

Audit-hardened version featuring:
- Patient-grouped validation (StratifiedGroupKFold / GroupKFold on USUBJID)
- Independent unseen-patient hold-out test set (respecting clean `split` col)
- Strict feature-leakage guard excluding `split`, IDs, target/outcome/post-outcome metadata
- Preservation of legitimate clinical & ECG predictors (QTC/QTCF/QTCB/QT/RR/HR/ECG/landmark)
- O(N log N) Fenwick-tree Harrell's and Uno's IPCW C-index handling ties & censoring
- Standardized survival estimands S(t|x), common horizons, IPCW t-AUC, IBS, RMST, KM calibration
- In-fold-only preprocessing, high-cardinality cap, deterministic seeds
- SHA-256 integrity-verified atomic checkpoints & non-overwriting immutable storage
- Distinct row, patient, sample, landmark, event, and censored reporting
"""

import bisect
import csv
import hashlib
import io
import json
import math
import os
import random
import re
import shutil
import stat
import threading
import uuid
import zipfile
from collections import defaultdict
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Sequence, Tuple

try:
    import joblib
    import numpy as np
    import pandas as pd
    from scipy.optimize import minimize
    from sklearn.compose import ColumnTransformer
    from sklearn.ensemble import (
        GradientBoostingRegressor,
        HistGradientBoostingClassifier,
        RandomForestClassifier,
    )
    from sklearn.impute import SimpleImputer
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import (
        average_precision_score,
        balanced_accuracy_score,
        brier_score_loss,
        f1_score,
        roc_auc_score,
    )
    from sklearn.model_selection import GroupKFold, StratifiedGroupKFold
    from sklearn.pipeline import Pipeline
    from sklearn.preprocessing import OneHotEncoder, StandardScaler
    from sklearn.utils.class_weight import compute_class_weight
    from reportlab.lib import colors
    from reportlab.lib.pagesizes import letter
    from reportlab.lib.styles import getSampleStyleSheet
    from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle

    HAS_ML_DEPS = True
    ML_IMPORT_ERROR = ""
except ImportError as _exc:
    HAS_ML_DEPS = False
    ML_IMPORT_ERROR = str(_exc)
    joblib = None
    np = None
    pd = None

try:
    import xgboost as xgb

    HAS_XGB = True
except ImportError:
    HAS_XGB = False
    xgb = None

try:
    from sksurv.ensemble import RandomSurvivalForest
    from sksurv.util import Surv

    HAS_SKSURV = True
except ImportError:
    HAS_SKSURV = False
    RandomSurvivalForest = None
    Surv = None


# ---------------------------------------------------------------------------
# Security & Integrity Constants / Pure-Stdlib Helpers
# ---------------------------------------------------------------------------

SAFE_ID_RE = re.compile(r"^[a-zA-Z0-9_-]{3,80}$")
MAX_ZIP_UNCOMPRESSED_BYTES = 512 * 1024 * 1024  # 512 MiB
MAX_ZIP_MEMBERS = 500
MAX_ZIP_COMPRESSION_RATIO = 100.0
COPY_CHUNK_BYTES = 1024 * 1024  # 1 MiB

PATIENT_ID_PRIORITY = (
    "USUBJID",
    "SUBJECT_ID",
    "PATIENT_ID",
    "SUBJID",
    "PATID",
)
IDENTIFIER_EXACT = set(PATIENT_ID_PRIORITY) | {
    "ID",
    "ROW_ID",
    "RECORD_ID",
    "SAMPLE_ID",
    "SPECIMEN_ID",
    "SITEID",
    "SITE_ID",
    "INVID",
    "CENTRE",
    "CENTER",
    "STUDYID",
    "DOMAIN",
}
SPLIT_EXACT = {
    "SPLIT",
    "DATA_SPLIT",
    "DATASET_SPLIT",
    "TRAIN_TEST",
    "TRAIN_VAL_TEST",
    "PARTITION",
    "SUBSET",
    "CV_FOLD",
    "FOLD",
    "SET",
    "COHORT_SPLIT",
}
LANDMARK_EXACT = {
    "LANDMARK",
    "LANDMARK_DAY",
    "LANDMARK_DAYS",
    "LANDMARK_TIME",
    "LM_DAY",
    "LM_DAYS",
    "LM_TIME",
}
SAMPLE_EXACT = {"SAMPLE_ID", "SPECIMEN_ID", "VISITNUM", "VISIT_ID", "ECG_ID"}
OUTCOME_EXACT = {
    "EVENT",
    "CENSOR",
    "CENSORED",
    "CNSR",
    "STATUS",
    "OUTCOME",
    "TARGET",
    "LABEL",
    "PFS",
    "PFS_EVENT",
    "PFSDAY",
    "PFS_DAY",
    "PFS_DAYS",
    "PFS_TIME",
    "OS",
    "OS_EVENT",
    "OSDAY",
    "OS_DAY",
    "OS_DAYS",
    "OS_TIME",
    "DFS",
    "EFS",
    "TTP",
    "TTPDAY",
    "TTP_DAY",
    "TTP_DAYS",
    "DEAD",
    "DEATH",
    "DEATHDAY",
    "DEATH_DAY",
    "DECEASED",
    "RELAPSE",
    "RECURRENCE",
    "BOR",
    "ORR",
    "DCR",
    "CBR",
    "BEST_RESPONSE",
    "RESPONSE_BEST",
    "PROG_DATE",
    "DATE_PROG",
    "PROGRESSION_DATE",
    "DISCONT_REASON",
    "EOS_REASON",
    "EOT_REASON",
}
OUTCOME_PREFIXES = (
    "PROG_",
    "PROGRESS_",
    "PROGRESSION_",
    "PD_",
    "PFS_",
    "OS_",
    "SURV_",
    "SURVIVAL_",
    "DEATH_",
    "FOLLOWUP_",
    "FU_DAY",
    "FU_TIME",
    "LAST_DAY",
    "LAST_VISIT",
    "LAST_KNOWN",
    "EOS_",
    "EOT_",
    "DISCONT_",
    "WITHDRAW_",
    "CENSOR_",
    "CNSR_",
    "BEST_RESP",
)
FUTURE_PREFIXES = (
    "POST_",
    "FUTURE_",
    "AFTER_",
    "NEXT_",
    "FINAL_",
    "EXIT_",
)
CLINICAL_VALIDITY_DISCLAIMER = (
    "Model metrics are computed strictly for research evaluation on unseen "
    "patient-grouped splits. High discrimination or calibration on retrospective "
    "or synthetic cohorts does NOT constitute proof of clinical validity or "
    "regulatory readiness. Prospective external validation is required."
)


def require_ml_deps() -> None:
    if not HAS_ML_DEPS:
        raise ImportError(
            "Required ML dependencies are missing "
            f"({ML_IMPORT_ERROR}). Install: pip install numpy pandas scipy "
            "scikit-learn joblib reportlab"
        )


def validate_safe_id(identifier: str, label: str = "id") -> str:
    if not identifier or not isinstance(identifier, str) or not SAFE_ID_RE.match(identifier):
        raise ValueError(f"Invalid {label}: contains disallowed characters or length.")
    return identifier


def verify_path_confined(base_dir: str, candidate_path: str) -> str:
    base_real = os.path.realpath(base_dir)
    cand_real = os.path.realpath(candidate_path)
    if cand_real != base_real and not cand_real.startswith(base_real + os.sep):
        raise ValueError("Path escapes authorized workspace boundary.")
    return cand_real


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(COPY_CHUNK_BYTES)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def ts_slug() -> str:
    return datetime.now(timezone.utc).strftime("%Y%m%d_%H%M%S")


def atomic_write_json(path: str, data: dict) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.{uuid.uuid4().hex[:8]}.tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2, default=str)
        os.replace(tmp, path)
    except Exception:
        if os.path.exists(tmp):
            os.remove(tmp)
        raise


def atomic_joblib_dump(obj: Any, path: str) -> str:
    require_ml_deps()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.{uuid.uuid4().hex[:8]}.tmp"
    try:
        joblib.dump(obj, tmp, compress=3)
        digest = sha256_file(tmp)
        os.replace(tmp, path)
        return digest
    except Exception:
        if os.path.exists(tmp):
            os.remove(tmp)
        raise


def verify_checkpoint_integrity(
    base_dir: str,
    ckpt_meta: dict,
    expected_dataset_sha256: Optional[str] = None,
    expected_splits_sha256: Optional[str] = None,
) -> str:
    filename = ckpt_meta.get("file", "")
    if not filename or os.path.basename(filename) != filename:
        raise ValueError("Invalid checkpoint filename.")
    ckpt_path = verify_path_confined(base_dir, os.path.join(base_dir, filename))
    if not os.path.exists(ckpt_path):
        raise FileNotFoundError(f"Checkpoint file missing: {filename}")
    expected_sha = ckpt_meta.get("sha256")
    if expected_sha:
        actual_sha = sha256_file(ckpt_path)
        if actual_sha != expected_sha:
            raise ValueError(f"Checkpoint checksum mismatch for {filename}.")
    if expected_dataset_sha256 and ckpt_meta.get("dataset_sha256"):
        if ckpt_meta["dataset_sha256"] != expected_dataset_sha256:
            raise ValueError("Checkpoint dataset SHA-256 does not match current dataset.")
    if expected_splits_sha256 and ckpt_meta.get("splits_sha256"):
        if ckpt_meta["splits_sha256"] != expected_splits_sha256:
            raise ValueError("Checkpoint split hash does not match current patient splits.")
    return ckpt_path


# ---------------------------------------------------------------------------
# Safe ZIP Validation & Streaming Extraction (Pure Stdlib)
# ---------------------------------------------------------------------------

def validate_zip_archive_safe(zip_path: str) -> zipfile.ZipInfo:
    """Validate archive member count, path traversal, symlinks, and bomb ratio."""
    with zipfile.ZipFile(zip_path, "r") as zf:
        infos = zf.infolist()
        if len(infos) > MAX_ZIP_MEMBERS:
            raise ValueError(f"ZIP contains too many entries ({len(infos)} > {MAX_ZIP_MEMBERS}).")
        total_uncompressed = 0
        csv_members: List[zipfile.ZipInfo] = []
        for info in infos:
            # Reject symlinks (POSIX mode in external_attr upper 16 bits)
            mode = (info.external_attr >> 16) & 0o170000
            if mode == stat.S_IFLNK:
                raise ValueError("ZIP archive contains forbidden symbolic links.")
            raw_name = info.filename.replace("\\", "/")
            if raw_name.startswith("/") or ".." in raw_name.split("/") or ":" in raw_name[:3]:
                raise ValueError(f"Unsafe path detected inside ZIP archive: '{info.filename}'.")
            if info.file_size < 0 or info.compress_size < 0:
                raise ValueError("Malformed ZIP entry size metadata.")
            total_uncompressed += info.file_size
            if total_uncompressed > MAX_ZIP_UNCOMPRESSED_BYTES:
                raise ValueError("ZIP total uncompressed size exceeds 512 MiB limit.")
            if info.compress_size > 0 and (info.file_size / info.compress_size) > MAX_ZIP_COMPRESSION_RATIO:
                raise ValueError("ZIP compression ratio exceeds safety ceiling (potential zip bomb).")
            if info.compress_size == 0 and info.file_size > 1024 * 1024:
                raise ValueError("Suspicious zero-compressed large entry in ZIP archive.")
            if (
                not info.is_dir()
                and raw_name.lower().endswith(".csv")
                and not os.path.basename(raw_name).startswith("._")
                and "__MACOSX" not in raw_name
            ):
                csv_members.append(info)
        if not csv_members:
            raise ValueError("ZIP archive contains no CSV file.")
        return max(csv_members, key=lambda m: m.file_size)


def extract_zip_csv_bounded(zip_path: str, dest_csv_path: str) -> str:
    target_member = validate_zip_archive_safe(zip_path)
    written = 0
    with zipfile.ZipFile(zip_path, "r") as zf:
        with zf.open(target_member, "r") as src, open(dest_csv_path, "wb") as dst:
            while True:
                chunk = src.read(COPY_CHUNK_BYTES)
                if not chunk:
                    break
                written += len(chunk)
                if written > MAX_ZIP_UNCOMPRESSED_BYTES:
                    raise ValueError("Extracted CSV exceeded 512 MiB safety limit.")
                dst.write(chunk)
    return os.path.basename(target_member.filename.replace("\\", "/"))


# ---------------------------------------------------------------------------
# Feature-Leakage Guard & Column Classification (Pure Stdlib)
# ---------------------------------------------------------------------------

def classify_column_leakage(
    col_name: str,
    progress_col: str,
    progressday_col: str,
) -> Optional[str]:
    """Return exclusion reason string if column risks leakage, else None.

    Legitimate clinical/ECG predictors (QTC, QTCF, QTCB, QT, PR, QRS, RR, HR,
    ECG*, LANDMARK_DAY, baseline demographics, labs, treatment arm) return None
    and are preserved.
    """
    upper = col_name.strip().upper()
    if col_name == progress_col or upper == progress_col.strip().upper():
        return "target"
    if col_name == progressday_col or upper == progressday_col.strip().upper():
        return "target"
    if upper in SPLIT_EXACT:
        return "split_column"
    if upper in IDENTIFIER_EXACT:
        return "identifier"
    if upper.endswith("_ID") and not upper.startswith(("ECG_", "LAB_", "BIOMARKER_")):
        return "identifier"
    if upper in OUTCOME_EXACT:
        return "outcome_metadata"
    if upper.startswith(OUTCOME_PREFIXES):
        return "outcome_metadata"
    if upper.startswith(FUTURE_PREFIXES):
        return "future_or_post_outcome"
    # Catch obvious outcome/future suffixes without touching QTC/ECG/clinical vars
    if upper.endswith(("_EVENT", "_CENSOR", "_CNSR", "_PFS", "_OS", "_OUTCOME", "_TARGET")):
        return "outcome_metadata"
    if upper.endswith(("_AFTER_PROG", "_POST_PD", "_POST_EVENT")):
        return "future_or_post_outcome"
    return None


def detect_patient_id_column(columns: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in PATIENT_ID_PRIORITY:
        if cand in upper_map:
            return upper_map[cand]
    return None


def detect_split_column(columns: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in ("SPLIT", "DATA_SPLIT", "DATASET_SPLIT", "TRAIN_TEST", "PARTITION"):
        if cand in upper_map:
            return upper_map[cand]
    return None


def detect_landmark_column(columns: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in sorted(LANDMARK_EXACT):
        if cand in upper_map:
            return upper_map[cand]
    return None


def detect_sample_column(columns: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in sorted(SAMPLE_EXACT):
        if cand in upper_map:
            return upper_map[cand]
    return None


def partition_columns_for_modeling(
    columns: Sequence[str],
    progress_col: str,
    progressday_col: str,
) -> Tuple[List[str], List[Dict[str, str]]]:
    candidate_features: List[str] = []
    excluded: List[Dict[str, str]] = []
    for col in columns:
        reason = classify_column_leakage(col, progress_col, progressday_col)
        if reason is not None:
            excluded.append({"column": col, "reason": reason})
        else:
            candidate_features.append(col)
    return candidate_features, excluded


# ---------------------------------------------------------------------------
# Patient-Grouped Hold-out & CV Splitting (Pure Stdlib — Zero Leakage)
# ---------------------------------------------------------------------------

def _hash_split_assignment(
    train_idx: List[int],
    test_idx: List[int],
    cv_folds: List[Tuple[List[int], List[int]]],
) -> str:
    payload = {
        "train": sorted(train_idx),
        "test": sorted(test_idx),
        "cv": [(sorted(tr), sorted(va)) for tr, va in cv_folds],
    }
    raw = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


def verify_zero_patient_overlap(
    groups: Sequence[Any],
    idx_a: Sequence[int],
    idx_b: Sequence[int],
    label: str = "split",
) -> int:
    set_a = {str(groups[i]) for i in idx_a}
    set_b = {str(groups[i]) for i in idx_b}
    overlap = len(set_a & set_b)
    if overlap > 0:
        raise ValueError(f"Patient-level leakage detected in {label}: {overlap} overlapping patients.")
    return overlap


def build_patient_grouped_holdout(
    groups: Sequence[Any],
    events: Sequence[int],
    split_values: Optional[Sequence[Any]] = None,
    test_fraction: float = 0.20,
    random_state: int = 42,
) -> Dict[str, Any]:
    """Create patient-isolated train/test indices.

    If a clean `split` column exists (containing train/val/dev and test markers)
    AND has zero patient overlap between train and test, honor it directly.
    Otherwise perform a deterministic stratified patient-grouped hold-out.
    """
    n = len(groups)
    if split_values is not None:
        norm = [str(v).strip().lower() if v is not None else "" for v in split_values]
        test_tokens = {"test", "holdout", "hold_out", "external", "eval_test"}
        train_tokens = {"train", "training", "val", "valid", "validation", "dev", "cv"}
        test_idx = [i for i, v in enumerate(norm) if v in test_tokens]
        train_idx = [i for i, v in enumerate(norm) if v in train_tokens]
        if test_idx and train_idx and (len(test_idx) + len(train_idx) == n):
            train_pats = {str(groups[i]) for i in train_idx}
            test_pats = {str(groups[i]) for i in test_idx}
            overlap = len(train_pats & test_pats)
            if overlap == 0:
                return {
                    "mode": "provided_split_column",
                    "train_indices": train_idx,
                    "test_indices": test_idx,
                    "patient_overlap_count": 0,
                    "warning": None,
                }
            warning = (
                f"Provided `split` column had {overlap} overlapping patient(s) across "
                "train/test; replaced with leak-free patient-grouped hold-out."
            )
        else:
            warning = "Provided `split` column did not cleanly separate train/test; using patient-grouped hold-out."
    else:
        warning = None

    pat_to_rows: Dict[str, List[int]] = defaultdict(list)
    pat_event: Dict[str, int] = {}
    for i, (g, e) in enumerate(zip(groups, events)):
        key = str(g)
        pat_to_rows[key].append(i)
        pat_event[key] = max(pat_event.get(key, 0), int(e))

    pos_pats = sorted([p for p, e in pat_event.items() if e == 1])
    neg_pats = sorted([p for p, e in pat_event.items() if e == 0])

    rng = random.Random(int(random_state))
    rng.shuffle(pos_pats)
    rng.shuffle(neg_pats)

    def _take_count(total: int) -> int:
        if total < 4:
            return 0
        return max(1, min(total - 2, int(round(total * test_fraction))))

    n_pos_test = _take_count(len(pos_pats))
    n_neg_test = _take_count(len(neg_pats))
    test_pats = set(pos_pats[:n_pos_test] + neg_pats[:n_neg_test])

    train_idx = [i for i, g in enumerate(groups) if str(g) not in test_pats]
    test_idx = [i for i, g in enumerate(groups) if str(g) in test_pats]
    overlap = verify_zero_patient_overlap(groups, train_idx, test_idx, "train_vs_test")
    return {
        "mode": "patient_grouped_holdout",
        "train_indices": train_idx,
        "test_indices": test_idx,
        "patient_overlap_count": overlap,
        "warning": warning,
    }


def build_patient_grouped_cv_folds(
    groups: Sequence[Any],
    events: Sequence[int],
    n_splits: int = 5,
    random_state: int = 42,
) -> List[Tuple[List[int], List[int]]]:
    """Deterministic stratified patient-grouped K-fold (pure stdlib).

    Works identically with or without scikit-learn and guarantees ZERO patient
    overlap across every (train_fold, val_fold).
    """
    pat_to_rows: Dict[str, List[int]] = defaultdict(list)
    pat_event: Dict[str, int] = {}
    for i, (g, e) in enumerate(zip(groups, events)):
        key = str(g)
        pat_to_rows[key].append(i)
        pat_event[key] = max(pat_event.get(key, 0), int(e))

    pos_pats = sorted([p for p, e in pat_event.items() if e == 1])
    neg_pats = sorted([p for p, e in pat_event.items() if e == 0])
    max_feasible = min(len(pos_pats), len(neg_pats))
    k = max(2, min(int(n_splits), max_feasible if max_feasible >= 2 else len(pat_to_rows)))

    rng = random.Random(int(random_state))
    rng.shuffle(pos_pats)
    rng.shuffle(neg_pats)

    fold_pats: List[set] = [set() for _ in range(k)]
    for idx, pat in enumerate(pos_pats):
        fold_pats[idx % k].add(pat)
    for idx, pat in enumerate(neg_pats):
        fold_pats[idx % k].add(pat)

    folds: List[Tuple[List[int], List[int]]] = []
    for f in range(k):
        val_set = fold_pats[f]
        tr_idx = [i for i, g in enumerate(groups) if str(g) not in val_set]
        va_idx = [i for i, g in enumerate(groups) if str(g) in val_set]
        if not tr_idx or not va_idx:
            continue
        verify_zero_patient_overlap(groups, tr_idx, va_idx, f"cv_fold_{f}")
        folds.append((tr_idx, va_idx))
    if len(folds) < 2:
        raise ValueError("Unable to form >=2 non-empty patient-grouped CV folds.")
    return folds


# ---------------------------------------------------------------------------
# Fast O(N log N) C-index (Harrell & Uno IPCW) — Pure Stdlib + Array Safe
# ---------------------------------------------------------------------------

class _FenwickTree:
    def __init__(self, size: int):
        self.n = size
        self.tree = [0.0] * (size + 1)
        self.total_val = 0.0

    def add(self, idx: int, delta: float) -> None:
        self.total_val += delta
        i = idx
        n = self.n
        tree = self.tree
        while i <= n:
            tree[i] += delta
            i += i & -i

    def prefix(self, idx: int) -> float:
        s = 0.0
        i = idx
        tree = self.tree
        while i > 0:
            s += tree[i]
            i -= i & -i
        return s


def harrell_c_index_fast(
    event_times: Sequence[float],
    predicted_risk: Sequence[float],
    event_observed: Sequence[int],
    event_weights: Optional[Sequence[float]] = None,
    tau: Optional[float] = None,
) -> Optional[float]:
    """O(N log N) Harrell's C-index (or Uno's IPCW C-index when event_weights given).

    Exact tie & censoring semantics:
    - Pair (i, j) is permissible iff e_i == 1 and (t_i < t_j or (t_i == t_j and e_j == 0))
      and (tau is None or t_i <= tau).
    - Contribution: 1.0 if r_i > r_j, 0.5 if r_i == r_j, 0.0 otherwise.
    - Returns None if no permissible pairs exist.
    """
    valid: List[Tuple[float, float, int, float]] = []
    n = len(event_times)
    for i in range(n):
        t = float(event_times[i])
        r = float(predicted_risk[i])
        e = int(event_observed[i])
        w = float(event_weights[i]) if event_weights is not None else 1.0
        if not (math.isfinite(t) and math.isfinite(r) and math.isfinite(w)):
            continue
        if w < 0.0:
            continue
        valid.append((t, r, 1 if e == 1 else 0, w))

    if len(valid) < 2:
        return None

    unique_risks = sorted({item[1] for item in valid})
    rank_map = {val: idx + 1 for idx, val in enumerate(unique_risks)}
    bit = _FenwickTree(len(unique_risks))

    by_time: Dict[float, List[Tuple[float, int, float]]] = defaultdict(list)
    for t, r, e, w in valid:
        by_time[t].append((r, e, w))

    concordant = 0.0
    permissible = 0.0

    for t in sorted(by_time.keys(), reverse=True):
        group = by_time[t]
        events_at_t = [(r, w) for r, e, w in group if e == 1]
        cens_at_t = [(r, w) for r, e, w in group if e == 0]

        # Insert censored observations at t FIRST so tied (event, censored) is permissible
        for r, _w in cens_at_t:
            bit.add(rank_map[r], 1.0)

        if tau is None or t <= tau:
            total_at_risk_after = bit.total_val
            if total_at_risk_after > 0.0:
                for r, w in events_at_t:
                    if w <= 0.0:
                        continue
                    rk = rank_map[r]
                    less = bit.prefix(rk - 1)
                    equal = bit.prefix(rk) - less
                    concordant += w * (less + 0.5 * equal)
                    permissible += w * total_at_risk_after

        # Insert events at t AFTER querying so tied (event, event) is NOT permissible
        for r, _w in events_at_t:
            bit.add(rank_map[r], 1.0)

    if permissible <= 0.0:
        return None
    return concordant / permissible


def fit_censoring_km(
    durations: Sequence[float],
    events: Sequence[int],
) -> Tuple[List[float], List[float]]:
    """Kaplan-Meier censoring survival function G(t) = P(C > t) fitted on training fold."""
    pairs = sorted(
        [(float(t), 1 if int(e) == 1 else 0) for t, e in zip(durations, events)],
        key=lambda x: x[0],
    )
    if not pairs:
        return [0.0], [1.0]
    n_at_risk = len(pairs)
    times_out: List[float] = []
    g_out: List[float] = []
    g_curr = 1.0
    i = 0
    total = len(pairs)
    while i < total:
        t = pairs[i][0]
        n_events = 0
        n_cens = 0
        while i < total and pairs[i][0] == t:
            if pairs[i][1] == 1:
                n_events += 1
            else:
                n_cens += 1
            i += 1
        if n_cens > 0 and n_at_risk > 0:
            g_curr *= (1.0 - (n_cens / n_at_risk))
            times_out.append(t)
            g_out.append(max(g_curr, 0.0))
        n_at_risk -= (n_events + n_cens)
    if not times_out:
        return [0.0], [1.0]
    return times_out, g_out


def eval_km_step(
    km_times: Sequence[float],
    km_surv: Sequence[float],
    query_t: float,
    left_limit: bool = False,
) -> float:
    idx = (
        bisect.bisect_left(km_times, query_t) - 1
        if left_limit
        else bisect.bisect_right(km_times, query_t) - 1
    )
    if idx < 0:
        return 1.0
    return float(km_surv[idx])


def fit_event_km(
    durations: Sequence[float],
    events: Sequence[int],
) -> Tuple[List[float], List[float]]:
    """Standard Kaplan-Meier event-free survival function S(t) = P(T > t)."""
    pairs = sorted(
        [(float(t), 1 if int(e) == 1 else 0) for t, e in zip(durations, events)],
        key=lambda x: x[0],
    )
    if not pairs:
        return [0.0], [1.0]
    n_at_risk = len(pairs)
    times_out: List[float] = []
    s_out: List[float] = []
    s_curr = 1.0
    i = 0
    total = len(pairs)
    while i < total:
        t = pairs[i][0]
        n_events = 0
        n_cens = 0
        while i < total and pairs[i][0] == t:
            if pairs[i][1] == 1:
                n_events += 1
            else:
                n_cens += 1
            i += 1
        if n_events > 0 and n_at_risk > 0:
            s_curr *= (1.0 - (n_events / n_at_risk))
            times_out.append(t)
            s_out.append(max(s_curr, 0.0))
        n_at_risk -= (n_events + n_cens)
    if not times_out:
        return [0.0], [1.0]
    return times_out, s_out


def uno_ipcw_c_index(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_risk: Sequence[float],
    eval_events: Sequence[int],
    tau: Optional[float] = None,
    min_g: float = 0.05,
) -> Optional[float]:
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    if tau is None:
        max_e = max((float(t) for t, e in zip(eval_times, eval_events) if int(e) == 1), default=0.0)
        tau = max_e
    weights: List[float] = []
    for t, e in zip(eval_times, eval_events):
        if int(e) == 1 and float(t) <= tau:
            g_left = eval_km_step(g_times, g_vals, float(t), left_limit=True)
            if g_left < min_g:
                weights.append(0.0)
            else:
                weights.append(1.0 / (g_left * g_left))
        else:
            weights.append(0.0)
    return harrell_c_index_fast(eval_times, eval_risk, eval_events, event_weights=weights, tau=tau)


def ipcw_brier_score_at(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_surv_at_h: Sequence[float],
    horizon: float,
    min_g: float = 0.05,
) -> Optional[float]:
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    total_sq = 0.0
    n = len(eval_times)
    if n == 0:
        return None
    for t, e, s_hat in zip(eval_times, eval_events, pred_surv_at_h):
        tf = float(t)
        sh = min(max(float(s_hat), 0.0), 1.0)
        if tf <= horizon and int(e) == 1:
            g_left = max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)
            total_sq += ((0.0 - sh) ** 2) / g_left
        elif tf > horizon:
            total_sq += ((1.0 - sh) ** 2) / g_h
    return total_sq / n


def integrated_brier_score(
    horizons: Sequence[float],
    brier_scores: Sequence[Optional[float]],
) -> Optional[float]:
    pts = [(float(h), float(b)) for h, b in zip(horizons, brier_scores) if b is not None and math.isfinite(b)]
    if len(pts) < 2:
        return pts[0][1] if pts else None
    pts.sort(key=lambda x: x[0])
    span = pts[-1][0] - pts[0][0]
    if span <= 0.0:
        return pts[0][1]
    area = 0.0
    for (t0, b0), (t1, b1) in zip(pts, pts[1:]):
        area += 0.5 * (b0 + b1) * (t1 - t0)
    return area / span


def ipcw_time_dependent_auc(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_prog_prob_at_h: Sequence[float],
    horizon: float,
    min_g: float = 0.05,
) -> Optional[float]:
    """Cumulative/dynamic IPCW ROC-AUC at horizon h."""
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    cases: List[Tuple[float, float]] = []
    controls: List[Tuple[float, float]] = []
    for t, e, score in zip(eval_times, eval_events, pred_prog_prob_at_h):
        tf = float(t)
        sc = float(score)
        if not (math.isfinite(tf) and math.isfinite(sc)):
            continue
        if tf <= horizon and int(e) == 1:
            g_left = max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)
            cases.append((sc, 1.0 / g_left))
        elif tf > horizon:
            controls.append((sc, 1.0 / g_h))
    if not cases or not controls:
        return None
    num = 0.0
    den = 0.0
    for sc_c, w_c in cases:
        for sc_k, w_k in controls:
            w = w_c * w_k
            den += w
            if sc_c > sc_k:
                num += w
            elif sc_c == sc_k:
                num += 0.5 * w
    return (num / den) if den > 0.0 else None


def select_standard_horizons(
    train_times: Sequence[float],
    train_events: Sequence[int],
    preferred_days: Sequence[float] = (90.0, 180.0, 365.0, 730.0),
) -> Tuple[List[float], float]:
    """Choose comparable clinical horizons strictly from training follow-up."""
    event_ts = sorted(float(t) for t, e in zip(train_times, train_events) if int(e) == 1 and float(t) > 0)
    all_ts = sorted(float(t) for t in train_times if float(t) > 0)
    if not all_ts:
        return [90.0, 180.0, 365.0], 365.0
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    tau = all_ts[min(len(all_ts) - 1, int(0.85 * len(all_ts)))]
    # Cap tau where censoring survival remains informative (>= 0.10)
    for t, g in zip(g_times, g_vals):
        if g < 0.10:
            tau = min(tau, t)
            break
    if event_ts:
        lo = event_ts[0]
        tau = max(tau, lo * 1.05)
    horizons = [float(h) for h in preferred_days if h <= tau and (not event_ts or h >= event_ts[0])]
    if len(horizons) < 2 and len(event_ts) >= 4:
        horizons = sorted({
            round(event_ts[int(0.25 * (len(event_ts) - 1))], 1),
            round(event_ts[int(0.50 * (len(event_ts) - 1))], 1),
            round(event_ts[int(0.75 * (len(event_ts) - 1))], 1),
        })
    if not horizons:
        horizons = [round(tau * 0.5, 1), round(tau, 1)]
    return horizons, float(tau)


# ---------------------------------------------------------------------------
# Breslow Baseline Calibration Helper & Standardized Survival Estimators
# ---------------------------------------------------------------------------

def _fit_breslow_baseline(durations, events, risk_scores):
    """Compute Breslow baseline cumulative hazard H0(t) given positive risk scores."""
    t = np.maximum(np.asarray(durations, dtype=float), 1e-6)
    e = np.asarray(events, dtype=int)
    r = np.maximum(np.asarray(risk_scores, dtype=float), 1e-12)
    order = np.argsort(-t, kind="mergesort")
    t_s, e_s, r_s = t[order], e[order], r[order]
    n = len(t_s)
    risk_sum = np.cumsum(r_s)
    for k in range(n - 2, -1, -1):
        if t_s[k] == t_s[k + 1]:
            risk_sum[k] = risk_sum[k + 1]
    t_asc, e_asc, rs_asc = t_s[::-1], e_s[::-1], risk_sum[::-1]
    unique_times = np.unique(t_asc[e_asc == 1])
    h0_list = []
    cum = 0.0
    for ut in unique_times:
        mask = (t_asc == ut) & (e_asc == 1)
        cum += float(np.sum(mask)) / max(float(rs_asc[mask][0]), 1e-12)
        h0_list.append(cum)
    return unique_times, np.asarray(h0_list, dtype=float)


def _eval_survival_from_breslow(baseline_times, baseline_h0, risk_scores, horizons):
    risk = np.maximum(np.asarray(risk_scores, dtype=float), 1e-12)
    hz = np.asarray(horizons, dtype=float)
    out = np.ones((len(risk), len(hz)), dtype=float)
    if len(baseline_times) == 0:
        return out
    for j, h in enumerate(hz):
        idx = int(np.searchsorted(baseline_times, h, side="right")) - 1
        h0 = float(baseline_h0[idx]) if idx >= 0 else 0.0
        out[:, j] = np.clip(np.exp(-h0 * risk), 0.0, 1.0)
    # Enforce monotone non-increasing survival probability over ordered horizons
    return np.minimum.accumulate(out, axis=1)


def _rmst_from_survival_grid(surv_matrix, horizons, tau):
    hz = np.asarray(horizons, dtype=float)
    t_grid = np.concatenate(([0.0], hz))
    s_grid = np.concatenate((np.ones((surv_matrix.shape[0], 1)), surv_matrix), axis=1)
    if tau > t_grid[-1]:
        t_grid = np.concatenate((t_grid, [tau]))
        s_grid = np.concatenate((s_grid, s_grid[:, -1:]), axis=1)
    dt = np.diff(t_grid)
    return np.sum(s_grid[:, :-1] * dt[None, :], axis=1)


class RidgeCoxPH:
    """L2-regularized Cox Proportional Hazards model (Breslow partial likelihood)."""

    def __init__(self, alpha: float = 0.25, max_iter: int = 250):
        self.alpha = alpha
        self.max_iter = max_iter
        self.coef_ = None
        self.baseline_times_ = None
        self.baseline_cum_hazard_ = None
        self.estimand_ = "Cox proportional hazards partial likelihood -> Breslow S(t|x)"

    def fit(self, X, durations, events):
        X = np.asarray(X, dtype=float)
        t = np.maximum(np.asarray(durations, dtype=float), 1e-6)
        e = np.asarray(events, dtype=int)
        order = np.argsort(-t, kind="mergesort")
        X_s, t_s, e_s = X[order], t[order], e[order]
        n, p = X_s.shape
        n_events = max(int(np.sum(e_s)), 1)

        def neg_ll_grad(beta):
            eta = np.clip(X_s @ beta, -20.0, 20.0)
            exp_eta = np.exp(eta)
            risk_sum = np.cumsum(exp_eta)
            for k in range(n - 2, -1, -1):
                if t_s[k] == t_s[k + 1]:
                    risk_sum[k] = risk_sum[k + 1]
            log_risk = np.log(np.maximum(risk_sum, 1e-12))
            ll = np.sum(e_s * (eta - log_risk))
            nll = -ll / n_events + 0.5 * self.alpha * np.sum(beta ** 2)

            weighted_X = X_s * exp_eta[:, None]
            cum_wX = np.cumsum(weighted_X, axis=0)
            for k in range(n - 2, -1, -1):
                if t_s[k] == t_s[k + 1]:
                    cum_wX[k] = cum_wX[k + 1]
            expected_X = cum_wX / np.maximum(risk_sum[:, None], 1e-12)
            grad_ll = np.sum((e_s[:, None]) * (X_s - expected_X), axis=0)
            grad = -grad_ll / n_events + self.alpha * beta
            return float(nll), grad

        res = minimize(
            neg_ll_grad,
            np.zeros(p),
            jac=True,
            method="L-BFGS-B",
            options={"maxiter": self.max_iter},
        )
        self.coef_ = res.x
        risk_tr = self.predict_risk(X)
        self.baseline_times_, self.baseline_cum_hazard_ = _fit_breslow_baseline(t, e, risk_tr)
        return self

    def predict_risk(self, X):
        X = np.asarray(X, dtype=float)
        return np.exp(np.clip(X @ self.coef_, -20.0, 20.0))

    def predict_survival_probabilities(self, X, horizons):
        return _eval_survival_from_breslow(
            self.baseline_times_, self.baseline_cum_hazard_, self.predict_risk(X), horizons
        )

    def predict_rmst(self, X, horizons, tau):
        return _rmst_from_survival_grid(
            self.predict_survival_probabilities(X, horizons), horizons, tau
        )


class SurvivalGradientModel:
    """Standardized XGBoost survival:cox (or HistGB fallback) with Breslow S(t|x)."""

    def __init__(self, use_xgb: bool = True, random_state: int = 42):
        self.use_xgb = bool(use_xgb and HAS_XGB)
        self.random_state = int(random_state)
        self.clf_ = None
        self.xgb_cox_ = None
        self.baseline_times_ = None
        self.baseline_cum_hazard_ = None
        self.log_risk_shift_ = 0.0
        self.estimand_ = (
            "XGBoost survival:cox relative hazard -> Breslow S(t|x)"
            if self.use_xgb
            else "HistGradientBoosting log-odds hazard proxy -> Breslow S(t|x)"
        )

    def fit(self, X, durations, events):
        X = np.asarray(X, dtype=float)
        t = np.maximum(np.asarray(durations, dtype=float), 1e-6)
        e = np.asarray(events, dtype=int)
        if self.use_xgb:
            # Ensure strictly non-zero signed labels (positive=event, negative=censored)
            y_cox = np.where(e == 1, t, -t)
            self.xgb_cox_ = xgb.XGBRegressor(
                objective="survival:cox",
                eval_metric="cox-nloglik",
                n_estimators=150,
                max_depth=4,
                learning_rate=0.05,
                subsample=0.8,
                colsample_bytree=0.8,
                random_state=self.random_state,
            )
            self.xgb_cox_.fit(X, y_cox)
            raw_risk = np.maximum(self.xgb_cox_.predict(X), 1e-6)
            log_r = np.clip(np.log(raw_risk), -10.0, 10.0)
        else:
            self.clf_ = HistGradientBoostingClassifier(
                max_iter=120,
                learning_rate=0.05,
                max_depth=4,
                random_state=self.random_state,
            ).fit(X, e)
            p = np.clip(self.clf_.predict_proba(X)[:, 1], 1e-4, 1.0 - 1e-4)
            log_r = np.clip(np.log(p / (1.0 - p)), -6.0, 6.0)

        self.log_risk_shift_ = float(np.mean(log_r))
        centered_risk = np.exp(np.clip(log_r - self.log_risk_shift_, -8.0, 8.0))
        self.baseline_times_, self.baseline_cum_hazard_ = _fit_breslow_baseline(t, e, centered_risk)
        return self

    def predict_risk(self, X):
        X = np.asarray(X, dtype=float)
        if self.xgb_cox_ is not None:
            raw_risk = np.maximum(self.xgb_cox_.predict(X), 1e-6)
            log_r = np.clip(np.log(raw_risk), -10.0, 10.0)
        else:
            p = np.clip(self.clf_.predict_proba(X)[:, 1], 1e-4, 1.0 - 1e-4)
            log_r = np.clip(np.log(p / (1.0 - p)), -6.0, 6.0)
        return np.exp(np.clip(log_r - self.log_risk_shift_, -8.0, 8.0))

    def predict_survival_probabilities(self, X, horizons):
        return _eval_survival_from_breslow(
            self.baseline_times_, self.baseline_cum_hazard_, self.predict_risk(X), horizons
        )

    def predict_rmst(self, X, horizons, tau):
        return _rmst_from_survival_grid(
            self.predict_survival_probabilities(X, horizons), horizons, tau
        )


class RandomSurvivalForestWrapper:
    """Standardized Random Survival Forest emitting native S(t|x) and RMST."""

    def __init__(self, random_state: int = 42):
        self.random_state = int(random_state)
        self.rsf_ = None
        self.estimand_ = "Random Survival Forest Nelson-Aalen/Kaplan-Meier leaf S(t|x)"

    def fit(self, X, durations, events):
        t = np.maximum(np.asarray(durations, dtype=float), 1e-6)
        e = np.asarray(events, dtype=bool)
        y_struct = Surv.from_arrays(event=e, time=t)
        self.rsf_ = RandomSurvivalForest(
            n_estimators=150,
            min_samples_split=10,
            min_samples_leaf=5,
            n_jobs=-1,
            random_state=self.random_state,
        )
        self.rsf_.fit(X, y_struct)
        return self

    def predict_risk(self, X):
        return np.asarray(self.rsf_.predict(X), dtype=float)

    def predict_survival_probabilities(self, X, horizons):
        surv_fns = self.rsf_.predict_survival_function(X)
        hz = np.asarray(horizons, dtype=float)
        out = np.ones((len(surv_fns), len(hz)), dtype=float)
        for i, fn in enumerate(surv_fns):
            max_x = float(fn.x[-1])
            min_x = float(fn.x[0])
            for j, h in enumerate(hz):
                if h < min_x:
                    out[i, j] = 1.0
                elif h > max_x:
                    out[i, j] = float(fn(max_x))
                else:
                    out[i, j] = float(fn(h))
        return np.clip(np.minimum.accumulate(out, axis=1), 0.0, 1.0)

    def predict_rmst(self, X, horizons, tau):
        return _rmst_from_survival_grid(
            self.predict_survival_probabilities(X, horizons), horizons, tau
        )


# ---------------------------------------------------------------------------
# Dataset Manager (Streaming Ingestion, Schema & Patient Reporting)
# ---------------------------------------------------------------------------

class NovartisDatasetManager:
    def __init__(self, workspace_dir: str):
        require_ml_deps()
        self.workspace_dir = workspace_dir
        self.datasets_dir = os.path.join(workspace_dir, "datasets")
        os.makedirs(self.datasets_dir, exist_ok=True)

    def list_datasets(self) -> List[dict]:
        items: List[dict] = []
        for d in sorted(os.listdir(self.datasets_dir), reverse=True):
            mp = os.path.join(self.datasets_dir, d, "manifest.json")
            if os.path.exists(mp):
                with open(mp, "r", encoding="utf-8") as f:
                    items.append(json.load(f))
        return items

    def get_dataset(self, dataset_id: str) -> dict:
        validate_safe_id(dataset_id, "dataset_id")
        mp = verify_path_confined(
            self.datasets_dir, os.path.join(self.datasets_dir, dataset_id, "manifest.json")
        )
        if not os.path.exists(mp):
            raise FileNotFoundError(f"Dataset {dataset_id} not found.")
        with open(mp, "r", encoding="utf-8") as f:
            return json.load(f)

    def ingest_upload_file(self, filename: str, temp_file_path: str, file_sha256: Optional[str] = None) -> dict:
        """Ingest dataset directly from a streamed temporary file (never full-file RAM)."""
        safe_filename = os.path.basename((filename or "dataset.csv").replace("\\", "/"))
        ext = os.path.splitext(safe_filename)[1].lower()
        if ext not in (".csv", ".zip"):
            raise ValueError(f"Unsupported file type '{ext}'. Upload a .csv or .zip file.")

        sha256 = file_sha256 or sha256_file(temp_file_path)
        dataset_id = f"ds_{ts_slug()}_{uuid.uuid4().hex[:6]}"
        ds_dir = os.path.join(self.datasets_dir, dataset_id)
        os.makedirs(ds_dir, exist_ok=False)

        raw_path = os.path.join(ds_dir, f"upload{ext}")
        csv_path = os.path.join(ds_dir, "validated_dataset.csv")
        try:
            shutil.copyfile(temp_file_path, raw_path)
            if ext == ".zip":
                extracted_name = extract_zip_csv_bounded(raw_path, csv_path)
            else:
                shutil.copyfile(raw_path, csv_path)
                extracted_name = safe_filename

            validation = self.validate_csv(csv_path)
            manifest = {
                "dataset_id": dataset_id,
                "original_filename": safe_filename,
                "extracted_csv_name": extracted_name,
                "sha256": sha256,
                "uploaded_at": utc_now_iso(),
                "csv_path": csv_path,
                "validation": validation,
            }
            atomic_write_json(os.path.join(ds_dir, "manifest.json"), manifest)
            return manifest
        except Exception:
            shutil.rmtree(ds_dir, ignore_errors=True)
            raise

    def ingest_upload(self, filename: str, raw_bytes: bytes) -> dict:
        """Compatibility wrapper that writes to a temp file and calls ingest_upload_file."""
        import tempfile

        ext = os.path.splitext(filename or "dataset.csv")[1].lower()
        with tempfile.NamedTemporaryFile(suffix=ext, delete=False) as tf:
            tf.write(raw_bytes)
            tmp_path = tf.name
        try:
            return self.ingest_upload_file(filename, tmp_path)
        finally:
            if os.path.exists(tmp_path):
                os.remove(tmp_path)

    def validate_csv(self, csv_path: str) -> dict:
        df = pd.read_csv(csv_path, low_memory=False)
        if df.empty:
            raise ValueError("Dataset is empty.")

        cols_upper = {c.strip().upper(): c for c in df.columns}
        if "PROGRESS" not in cols_upper:
            raise ValueError("Missing required target column 'PROGRESS'.")
        if "PROGRESSDAY" not in cols_upper:
            raise ValueError("Missing required target column 'PROGRESSDAY'.")

        prog_col = cols_upper["PROGRESS"]
        day_col = cols_upper["PROGRESSDAY"]
        patient_col = detect_patient_id_column(df.columns)
        split_col = detect_split_column(df.columns)
        landmark_col = detect_landmark_column(df.columns)
        sample_col = detect_sample_column(df.columns)

        n_dup_rows = int(df.duplicated().sum())
        if n_dup_rows > 0:
            df = df.drop_duplicates().copy()

        raw_prog = df[prog_col]
        if raw_prog.dtype == object or str(raw_prog.dtype) == "category" or raw_prog.dtype == bool:
            mapping = {
                "1": 1, "1.0": 1, "yes": 1, "y": 1, "true": 1, "progressed": 1,
                "0": 0, "0.0": 0, "no": 0, "n": 0, "false": 0, "censored": 0,
            }
            mapped = raw_prog.astype(str).str.strip().str.lower().map(mapping)
        else:
            mapped = pd.to_numeric(raw_prog, errors="coerce")

        days = pd.to_numeric(df[day_col], errors="coerce")
        valid_mask = mapped.isin([0, 1]) & days.notna() & np.isfinite(days) & (days >= 0)
        dropped_rows = int((~valid_mask).sum())
        df_clean = df.loc[valid_mask].copy()
        df_clean[prog_col] = mapped.loc[valid_mask].astype(int)
        df_clean[day_col] = days.loc[valid_mask].astype(float)

        if len(df_clean) < 25:
            raise ValueError(f"Too few valid rows after target validation ({len(df_clean)} < 25).")

        n_pos = int((df_clean[prog_col] == 1).sum())
        n_neg = int((df_clean[prog_col] == 0).sum())
        if n_pos < 5 or n_neg < 5:
            raise ValueError(
                f"Both PROGRESS=1 and PROGRESS=0 need >=5 observations (got pos={n_pos}, neg={n_neg})."
            )

        groups = (
            df_clean[patient_col].astype(str).tolist()
            if patient_col is not None
            else [f"ROW_{i}" for i in range(len(df_clean))]
        )
        n_unique_patients = len(set(groups))

        # Patient-level event/censoring counts (ever progressed vs never progressed)
        pat_events: Dict[str, int] = {}
        for g, e in zip(groups, df_clean[prog_col].tolist()):
            pat_events[g] = max(pat_events.get(g, 0), int(e))
        n_patient_events = sum(1 for v in pat_events.values() if v == 1)
        n_patient_censored = n_unique_patients - n_patient_events

        n_samples = int(df_clean[sample_col].nunique(dropna=True)) if sample_col else len(df_clean)
        n_landmarks = int(df_clean[landmark_col].nunique(dropna=True)) if landmark_col else 1

        candidate_features, excluded_cols = partition_columns_for_modeling(
            list(df_clean.columns), prog_col, day_col
        )
        if not candidate_features:
            raise ValueError("No legitimate predictor columns remain after leakage filtering.")

        cleaned_path = os.path.join(os.path.dirname(csv_path), "cleaned_dataset.csv")
        df_clean.to_csv(cleaned_path, index=False)

        num_cols = [c for c in candidate_features if pd.api.types.is_numeric_dtype(df_clean[c])]
        cat_cols = [c for c in candidate_features if c not in num_cols]
        id_cols = [e["column"] for e in excluded_cols if e["reason"] == "identifier"]

        return {
            "valid": True,
            "total_raw_rows": int(len(df) + n_dup_rows),
            "valid_rows": int(len(df_clean)),
            "dropped_invalid_target_rows": dropped_rows,
            "n_duplicate_rows_removed": n_dup_rows,
            "n_unique_patients": int(n_unique_patients),
            "n_samples": int(n_samples),
            "n_landmarks": int(n_landmarks),
            "n_events": n_pos,
            "n_censored": n_neg,
            "n_patient_events": int(n_patient_events),
            "n_patient_censored": int(n_patient_censored),
            "patient_id_col": patient_col,
            "split_col": split_col,
            "landmark_col": landmark_col,
            "sample_col": sample_col,
            "progress_col": prog_col,
            "progressday_col": day_col,
            "id_cols": id_cols,
            "excluded_columns": excluded_cols,
            "n_features": len(candidate_features),
            "n_numeric_features": len(num_cols),
            "n_categorical_features": len(cat_cols),
            "progress_positive_count": n_pos,
            "progress_negative_count": n_neg,
            "progress_rate": round(n_pos / len(df_clean), 4),
            "patient_progress_rate": round(n_patient_events / max(n_unique_patients, 1), 4),
            "progressday_min": float(df_clean[day_col].min()),
            "progressday_median": float(df_clean[day_col].median()),
            "progressday_max": float(df_clean[day_col].max()),
            "cleaned_csv_path": cleaned_path,
            "grouping_warning": (
                None if patient_col else
                "No USUBJID/patient ID column detected; treating each row as an independent patient."
            ),
            "clinical_validity_note": CLINICAL_VALIDITY_DISCLAIMER,
        }


# ---------------------------------------------------------------------------
# Training Engine (Leak-Free Patient-Grouped CV + Unseen Test Evaluation)
# ---------------------------------------------------------------------------

class NovartisTrainingEngine:
    def __init__(self, workspace_dir: str):
        require_ml_deps()
        self.workspace_dir = workspace_dir
        self.runs_dir = os.path.join(workspace_dir, "runs")
        os.makedirs(self.runs_dir, exist_ok=True)
        self._active_lock = threading.Lock()
        self._state_lock = threading.Lock()
        self._active_threads: Dict[str, threading.Thread] = {}
        self._controls: Dict[str, dict] = {}
        self._recover_interrupted_runs()

    def _recover_interrupted_runs(self) -> None:
        for r in os.listdir(self.runs_dir):
            sp = os.path.join(self.runs_dir, r, "state.json")
            if os.path.exists(sp):
                with open(sp, "r", encoding="utf-8") as f:
                    st = json.load(f)
                if st.get("status") == "RUNNING":
                    st["status"] = "PAUSED"
                    st["current_stage"] = "Interrupted - Ready to Resume"
                    self._log(r, st, "Recovered interrupted run from checkpoint after backend restart.")

    def _run_dir(self, run_id: str) -> str:
        validate_safe_id(run_id, "run_id")
        return verify_path_confined(self.runs_dir, os.path.join(self.runs_dir, run_id))

    def has_active_run(self) -> bool:
        with self._active_lock:
            return any(t.is_alive() for t in self._active_threads.values())

    def list_runs(self) -> List[dict]:
        runs: List[dict] = []
        for r in sorted(os.listdir(self.runs_dir), reverse=True):
            sp = os.path.join(self.runs_dir, r, "state.json")
            if os.path.exists(sp):
                with open(sp, "r", encoding="utf-8") as f:
                    runs.append(json.load(f))
        return runs

    def _load_state(self, run_id: str) -> dict:
        with self._state_lock:
            path = os.path.join(self._run_dir(run_id), "state.json")
            if not os.path.exists(path):
                raise FileNotFoundError(f"Run {run_id} not found.")
            with open(path, "r", encoding="utf-8") as f:
                return json.load(f)

    def _save_state(self, run_id: str, state: dict) -> None:
        with self._state_lock:
            state["updated_at"] = utc_now_iso()
            atomic_write_json(os.path.join(self._run_dir(run_id), "state.json"), state)

    def _log(self, run_id: str, state: dict, msg: str) -> None:
        line = f"[{utc_now_iso()}] {msg}"
        state["logs"].append(line)
        if len(state["logs"]) > 500:
            state["logs"] = state["logs"][-500:]
        log_path = os.path.join(self._run_dir(run_id), "train.log")
        with open(log_path, "a", encoding="utf-8") as f:
            f.write(line + "\n")
        self._save_state(run_id, state)

    def create_run(self, manifest: dict, n_splits: int = 5, random_state: int = 42) -> str:
        run_id = f"run_{ts_slug()}_{uuid.uuid4().hex[:6]}"
        rdir = self._run_dir(run_id)
        os.makedirs(os.path.join(rdir, "checkpoints"), exist_ok=False)
        os.makedirs(os.path.join(rdir, "models"), exist_ok=False)
        os.makedirs(os.path.join(rdir, "reports"), exist_ok=False)

        n_splits = max(2, min(int(n_splits), 10))
        state = {
            "run_id": run_id,
            "dataset_id": manifest["dataset_id"],
            "dataset_sha256": manifest.get("sha256", ""),
            "cleaned_csv_path": manifest["validation"]["cleaned_csv_path"],
            "validation": manifest["validation"],
            "config": {"n_splits": n_splits, "random_state": int(random_state), "test_fraction": 0.20},
            "split_summary": {},
            "status": "QUEUED",
            "progress_pct": 0.0,
            "current_stage": "Initialized",
            "current_model": None,
            "current_fold": None,
            "completed_steps": [],
            "checkpoints": [],
            "classification_results": {},
            "survival_results": {},
            "best_models": {},
            "report_paths": {},
            "logs": [],
            "error": None,
            "created_at": utc_now_iso(),
            "updated_at": utc_now_iso(),
        }
        self._save_state(run_id, state)
        return run_id

    def start_run(self, run_id: str) -> dict:
        validate_safe_id(run_id, "run_id")
        with self._active_lock:
            existing = self._active_threads.get(run_id)
            if existing is not None and existing.is_alive():
                return self.get_status(run_id)
            if any(t.is_alive() for t in self._active_threads.values()):
                raise RuntimeError("Another training run is already active on this backend.")
            ctrl = {"pause": threading.Event(), "stop": threading.Event()}
            self._controls[run_id] = ctrl
            t = threading.Thread(target=self._execute_run, args=(run_id, ctrl), daemon=True)
            self._active_threads[run_id] = t
            t.start()
        return self.get_status(run_id)

    def pause_run(self, run_id: str) -> dict:
        validate_safe_id(run_id, "run_id")
        ctrl = self._controls.get(run_id)
        if ctrl:
            ctrl["pause"].set()
        return self.get_status(run_id)

    def stop_run(self, run_id: str) -> dict:
        validate_safe_id(run_id, "run_id")
        ctrl = self._controls.get(run_id)
        if ctrl:
            ctrl["stop"].set()
        state = self._load_state(run_id)
        if state["status"] in ("PAUSED", "QUEUED"):
            state["status"] = "STOPPED"
            self._log(run_id, state, "Training stopped by user while paused.")
        return self.get_status(run_id)

    def resume_run(self, run_id: str) -> dict:
        state = self._load_state(run_id)
        if state["status"] == "COMPLETED":
            return state
        return self.start_run(run_id)

    def get_status(self, run_id: str) -> dict:
        return self._load_state(run_id)

    def _select_fold_features(self, X_train_df, y_days_train) -> Tuple[List[str], List[Dict[str, str]]]:
        """Leak-free feature selection computed strictly inside each training fold."""
        kept: List[str] = []
        dropped: List[Dict[str, str]] = []
        y_t = np.asarray(y_days_train, dtype=float)
        for c in X_train_df.columns:
            col = X_train_df[c]
            if col.isna().mean() > 0.95:
                dropped.append({"column": c, "reason": "high_missing_in_train"})
                continue
            if col.nunique(dropna=True) <= 1:
                dropped.append({"column": c, "reason": "constant_in_train"})
                continue
            if pd.api.types.is_numeric_dtype(col):
                vals = col.to_numpy(dtype=float)
                ok = np.isfinite(vals) & np.isfinite(y_t)
                if ok.sum() >= 10 and np.std(vals[ok]) > 0 and np.std(y_t[ok]) > 0:
                    corr = abs(float(np.corrcoef(vals[ok], y_t[ok])[0, 1]))
                    if corr > 0.995:
                        dropped.append({"column": c, "reason": "suspected_target_proxy_in_train"})
                        continue
            kept.append(c)
        return kept, dropped

    def _build_preprocessor(self, X_train_df, scale_numeric: bool = False):
        num_cols = [c for c in X_train_df.columns if pd.api.types.is_numeric_dtype(X_train_df[c])]
        cat_cols = [c for c in X_train_df.columns if c not in num_cols]
        transformers = []
        if num_cols:
            num_steps = [("imputer", SimpleImputer(strategy="median"))]
            if scale_numeric:
                num_steps.append(("scaler", StandardScaler()))
            transformers.append(("num", Pipeline(num_steps), num_cols))
        if cat_cols:
            cat_pipe = Pipeline([
                ("imputer", SimpleImputer(strategy="most_frequent")),
                ("ohe", OneHotEncoder(
                    handle_unknown="infrequent_if_exist",
                    max_categories=30,
                    min_frequency=2,
                    sparse_output=False,
                )),
            ])
            transformers.append(("cat", cat_pipe, cat_cols))
        return ColumnTransformer(transformers=transformers, remainder="drop")

    def _check_control(self, run_id, state, ctrl) -> str:
        if ctrl["stop"].is_set():
            state["status"] = "STOPPED"
            self._log(run_id, state, "Stop signal received. Checkpoint preserved; halting safely.")
            return "STOP"
        if ctrl["pause"].is_set():
            state["status"] = "PAUSED"
            self._log(run_id, state, "Pause signal received. Checkpoint saved; training paused.")
            return "PAUSE"
        return "CONTINUE"

    def _save_checkpoint(self, run_id, state, step_key, payload, splits_sha256: str) -> None:
        ckpt_idx = len(state["checkpoints"]) + 1
        ckpt_filename = f"ckpt_{ckpt_idx:04d}_{step_key}.joblib"
        ckpt_dir = os.path.join(self._run_dir(run_id), "checkpoints")
        ckpt_path = os.path.join(ckpt_dir, ckpt_filename)
        digest = atomic_joblib_dump(payload, ckpt_path)
        state["checkpoints"].append({
            "step_key": step_key,
            "file": ckpt_filename,
            "sha256": digest,
            "dataset_sha256": state.get("dataset_sha256", ""),
            "splits_sha256": splits_sha256,
            "saved_at": utc_now_iso(),
        })
        if step_key not in state["completed_steps"]:
            state["completed_steps"].append(step_key)
        self._save_state(run_id, state)

    def _load_latest_checkpoint(self, run_id, state, prefix: str, splits_sha256: str):
        matches = [c for c in state["checkpoints"] if c["step_key"].startswith(prefix)]
        if not matches:
            return None
        latest = matches[-1]
        ckpt_dir = os.path.join(self._run_dir(run_id), "checkpoints")
        ckpt_path = verify_checkpoint_integrity(
            ckpt_dir,
            latest,
            expected_dataset_sha256=state.get("dataset_sha256") or None,
            expected_splits_sha256=splits_sha256,
        )
        return joblib.load(ckpt_path)

    def _balanced_dict(self, y):
        classes = np.array([0, 1])
        weights = compute_class_weight("balanced", classes=classes, y=y)
        return {0: float(weights[0]), 1: float(weights[1])}

    def _patient_level_subset_indices(self, groups, landmark_vals=None) -> List[int]:
        """Select one primary observation per unique patient (earliest landmark if available)."""
        chosen: Dict[str, Tuple[Any, int]] = {}
        for i, g in enumerate(groups):
            key = str(g)
            lm = landmark_vals[i] if landmark_vals is not None else i
            if key not in chosen or lm < chosen[key][0]:
                chosen[key] = (lm, i)
        return sorted(v[1] for v in chosen.values())

    def _evaluate_survival_predictions(
        self,
        train_times,
        train_events,
        eval_times,
        eval_events,
        risk_scores,
        surv_matrix,
        horizons,
        tau,
        groups_eval,
        landmark_eval=None,
    ) -> dict:
        h_c = harrell_c_index_fast(eval_times, risk_scores, eval_events)
        u_c = uno_ipcw_c_index(train_times, train_events, eval_times, risk_scores, eval_events, tau=tau)

        t_aucs: Dict[str, Optional[float]] = {}
        briers: Dict[str, Optional[float]] = {}
        brier_list: List[Optional[float]] = []
        for j, h in enumerate(horizons):
            hk = str(int(round(h)))
            prog_prob_h = 1.0 - surv_matrix[:, j]
            auc_h = ipcw_time_dependent_auc(train_times, train_events, eval_times, eval_events, prog_prob_h, h)
            bs_h = ipcw_brier_score_at(train_times, train_events, eval_times, eval_events, surv_matrix[:, j], h)
            t_aucs[hk] = round(auc_h, 4) if auc_h is not None else None
            briers[hk] = round(bs_h, 4) if bs_h is not None else None
            brier_list.append(bs_h)

        ibs = integrated_brier_score(horizons, brier_list)

        # Calibration at primary horizon (median horizon) via observed KM event rate
        mid_j = len(horizons) // 2
        primary_h = float(horizons[mid_j])
        pred_prog_mid = 1.0 - surv_matrix[:, mid_j]
        q33, q66 = np.quantile(risk_scores, [0.333, 0.667])
        low_mask = risk_scores <= q33
        high_mask = risk_scores >= q66

        def _km_event_rate(mask):
            if np.sum(mask) < 3:
                return None
            kt, ks = fit_event_km(np.asarray(eval_times)[mask], np.asarray(eval_events)[mask])
            return round(1.0 - eval_km_step(kt, ks, primary_h, left_limit=False), 4)

        low_obs_km = _km_event_rate(low_mask)
        high_obs_km = _km_event_rate(high_mask)
        low_pred_mean = round(float(np.mean(pred_prog_mid[low_mask])), 4) if np.sum(low_mask) > 0 else None
        high_pred_mean = round(float(np.mean(pred_prog_mid[high_mask])), 4) if np.sum(high_mask) > 0 else None

        # Patient-level C-index (one observation per unique patient)
        pat_idx = self._patient_level_subset_indices(groups_eval, landmark_eval)
        pat_c = harrell_c_index_fast(
            [eval_times[i] for i in pat_idx],
            [risk_scores[i] for i in pat_idx],
            [eval_events[i] for i in pat_idx],
        )

        # RMST MAE (computed strictly on observed events <= tau for stability)
        rmst_pred = _rmst_from_survival_grid(surv_matrix, horizons, tau)
        ev_mask = (np.asarray(eval_events) == 1) & (np.asarray(eval_times) <= tau)
        rmst_mae = (
            float(np.mean(np.abs(np.asarray(eval_times)[ev_mask] - rmst_pred[ev_mask])))
            if np.sum(ev_mask) > 0
            else None
        )

        return {
            "c_index": round(h_c, 4) if h_c is not None else 0.5,
            "harrell_c_index": round(h_c, 4) if h_c is not None else None,
            "ipcw_c_index": round(u_c, 4) if u_c is not None else None,
            "patient_level_c_index": round(pat_c, 4) if pat_c is not None else None,
            "integrated_brier_score": round(ibs, 4) if ibs is not None else None,
            "brier_scores_by_horizon": briers,
            "time_dependent_aucs": t_aucs,
            "horizon_days": [float(round(h, 1)) for h in horizons],
            "primary_horizon_days": float(round(primary_h, 1)),
            "tau_days": float(round(tau, 1)),
            "event_day_mae": round(rmst_mae, 2) if rmst_mae is not None else 0.0,
            "low_risk_tertile_prog_rate": low_obs_km if low_obs_km is not None else 0.0,
            "high_risk_tertile_prog_rate": high_obs_km if high_obs_km is not None else 0.0,
            "low_risk_predicted_prob": low_pred_mean,
            "high_risk_predicted_prob": high_pred_mean,
        }

    def _fit_classifier(self, model_name: str, X_tr_p, y_tr, seed: int):
        if model_name == "LogisticRegression_L2":
            return LogisticRegression(
                max_iter=1000, class_weight=self._balanced_dict(y_tr), random_state=seed
            ).fit(X_tr_p, y_tr)
        if model_name == "RandomForest_Incremental":
            return RandomForestClassifier(
                n_estimators=200,
                max_depth=8,
                class_weight=self._balanced_dict(y_tr),
                random_state=seed,
                n_jobs=-1,
            ).fit(X_tr_p, y_tr)
        if HAS_XGB and model_name == "XGBoost_Classifier":
            pos_w = max((y_tr == 0).sum() / max((y_tr == 1).sum(), 1), 1.0)
            return xgb.XGBClassifier(
                n_estimators=150,
                max_depth=4,
                learning_rate=0.05,
                subsample=0.85,
                colsample_bytree=0.85,
                scale_pos_weight=pos_w,
                eval_metric="logloss",
                random_state=seed,
            ).fit(X_tr_p, y_tr)
        return HistGradientBoostingClassifier(
            max_iter=120, learning_rate=0.06, max_depth=5, random_state=seed
        ).fit(X_tr_p, y_tr)

    def _fit_survival_model(self, model_name: str, X_tr_p, t_tr, e_tr, seed: int):
        if model_name == "CoxPH_Ridge":
            return RidgeCoxPH(alpha=0.25).fit(X_tr_p, t_tr, e_tr)
        if model_name == "RandomSurvivalForest":
            return RandomSurvivalForestWrapper(random_state=seed).fit(X_tr_p, t_tr, e_tr)
        return SurvivalGradientModel(use_xgb=HAS_XGB, random_state=seed).fit(X_tr_p, t_tr, e_tr)

    def _execute_run(self, run_id: str, ctrl: dict) -> None:
        state = self._load_state(run_id)
        try:
            state["status"] = "RUNNING"
            state["error"] = None
            seed = int(state["config"]["random_state"])
            resuming = len(state["completed_steps"]) > 0
            self._log(run_id, state, f"{'Resuming' if resuming else 'Starting'} leak-free patient-grouped run {run_id}.")

            val = state["validation"]
            df = pd.read_csv(state["cleaned_csv_path"], low_memory=False)
            prog_col = val["progress_col"]
            day_col = val["progressday_col"]
            patient_col = val.get("patient_id_col")
            split_col = val.get("split_col")
            landmark_col = val.get("landmark_col")

            groups_all = (
                df[patient_col].astype(str).tolist()
                if patient_col and patient_col in df.columns
                else [f"ROW_{i}" for i in range(len(df))]
            )
            split_vals = df[split_col].tolist() if split_col and split_col in df.columns else None
            landmark_vals = df[landmark_col].to_numpy() if landmark_col and landmark_col in df.columns else None

            candidate_cols, excluded_cols = partition_columns_for_modeling(list(df.columns), prog_col, day_col)
            y_prog_all = df[prog_col].to_numpy(dtype=int)
            y_days_all = df[day_col].to_numpy(dtype=float)

            # Build isolated unseen-patient test holdout + inner patient-grouped CV
            holdout = build_patient_grouped_holdout(
                groups=groups_all,
                events=y_prog_all.tolist(),
                split_values=split_vals,
                test_fraction=float(state["config"].get("test_fraction", 0.20)),
                random_state=seed,
            )
            train_pool_idx = holdout["train_indices"]
            test_idx = holdout["test_indices"]

            groups_tr_pool = [groups_all[i] for i in train_pool_idx]
            events_tr_pool = [int(y_prog_all[i]) for i in train_pool_idx]
            cv_folds = build_patient_grouped_cv_folds(
                groups=groups_tr_pool,
                events=events_tr_pool,
                n_splits=int(state["config"]["n_splits"]),
                random_state=seed,
            )
            splits_sha = _hash_split_assignment(train_pool_idx, test_idx, cv_folds)

            horizons, tau = select_standard_horizons(
                y_days_all[train_pool_idx], y_prog_all[train_pool_idx]
            )

            split_summary = {
                "mode": holdout["mode"],
                "patient_id_col": patient_col or "ROW_FALLBACK",
                "train_rows": len(train_pool_idx),
                "train_patients": len(set(groups_tr_pool)),
                "test_rows": len(test_idx),
                "test_patients": len({groups_all[i] for i in test_idx}),
                "patient_overlap_count": holdout["patient_overlap_count"],
                "n_cv_folds": len(cv_folds),
                "standard_horizons_days": [float(round(h, 1)) for h in horizons],
                "tau_days": float(round(tau, 1)),
                "splits_sha256": splits_sha,
                "warning": holdout.get("warning"),
            }
            state["split_summary"] = split_summary

            if "prep_done" not in state["completed_steps"]:
                state["current_stage"] = "Patient-Grouped Split & Leakage Check"
                self._log(
                    run_id,
                    state,
                    f"Split mode={holdout['mode']} | train={split_summary['train_patients']} patients "
                    f"({split_summary['train_rows']} rows), test={split_summary['test_patients']} unseen patients "
                    f"({split_summary['test_rows']} rows), overlap=0, CV folds={len(cv_folds)}, horizons={split_summary['standard_horizons_days']}d."
                )
                if holdout.get("warning"):
                    self._log(run_id, state, f"NOTE: {holdout['warning']}")
                self._save_checkpoint(
                    run_id, state, "prep_done",
                    {"candidate_cols": candidate_cols, "excluded_cols": excluded_cols, "split_summary": split_summary},
                    splits_sha,
                )

            X_pool = df.iloc[train_pool_idx][candidate_cols].reset_index(drop=True)
            y_prog_pool = y_prog_all[train_pool_idx]
            y_days_pool = y_days_all[train_pool_idx]
            lm_pool = landmark_vals[train_pool_idx] if landmark_vals is not None else None

            X_test = df.iloc[test_idx][candidate_cols].reset_index(drop=True) if test_idx else None
            y_prog_test = y_prog_all[test_idx] if test_idx else None
            y_days_test = y_days_all[test_idx] if test_idx else None
            groups_test = [groups_all[i] for i in test_idx] if test_idx else []
            lm_test = landmark_vals[test_idx] if (landmark_vals is not None and test_idx) else None

            clf_specs = [
                ("LogisticRegression_L2", True),
                ("RandomForest_Incremental", False),
                ("XGBoost_Classifier" if HAS_XGB else "HistGradientBoosting_Classifier", False),
            ]
            surv_specs = [
                ("CoxPH_Ridge", True),
                ("XGBoost_Survival_Cox" if HAS_XGB else "GradientSurvival_Risk", True),
            ]
            if HAS_SKSURV:
                surv_specs.append(("RandomSurvivalForest", False))

            total_units = (len(clf_specs) + len(surv_specs)) * len(cv_folds) + 2
            done_units = len([s for s in state["completed_steps"] if s.startswith("fold_")])

            # 1) Patient-Grouped Progression Classification (PROGRESS)
            for model_name, scale_num in clf_specs:
                state["current_stage"] = "Training Progression Classifiers (Patient-Grouped CV)"
                state["current_model"] = model_name
                oof_probs = np.zeros(len(X_pool), dtype=float)
                fold_aucs: List[float] = []
                prev_oof = self._load_latest_checkpoint(run_id, state, f"oof_clf_{model_name}", splits_sha)
                if prev_oof is not None:
                    oof_probs = prev_oof["oof_probs"]
                    fold_aucs = list(prev_oof.get("fold_aucs", []))

                for fold_idx, (tr_idx, va_idx) in enumerate(cv_folds):
                    step_key = f"fold_clf_{model_name}_f{fold_idx}"
                    if step_key in state["completed_steps"]:
                        continue
                    if self._check_control(run_id, state, ctrl) != "CONTINUE":
                        return

                    state["current_fold"] = f"{fold_idx + 1}/{len(cv_folds)}"
                    self._save_state(run_id, state)

                    X_tr_raw, X_va_raw = X_pool.iloc[tr_idx], X_pool.iloc[va_idx]
                    y_tr, y_va = y_prog_pool[tr_idx], y_prog_pool[va_idx]
                    kept_f, _ = self._select_fold_features(X_tr_raw, y_days_pool[tr_idx])
                    pre = self._build_preprocessor(X_tr_raw[kept_f], scale_numeric=scale_num)
                    X_tr_p = pre.fit_transform(X_tr_raw[kept_f])
                    X_va_p = pre.transform(X_va_raw[kept_f])

                    if model_name == "RandomForest_Incremental":
                        chunk_prefix = f"chunk_{step_key}_"
                        chunk_ckpt = self._load_latest_checkpoint(run_id, state, chunk_prefix, splits_sha)
                        if chunk_ckpt is not None:
                            est, start_trees = chunk_ckpt["est"], chunk_ckpt["n_trees"]
                        else:
                            est = RandomForestClassifier(
                                n_estimators=0,
                                warm_start=True,
                                max_depth=8,
                                class_weight=self._balanced_dict(y_tr),
                                random_state=seed + fold_idx,
                                n_jobs=-1,
                            )
                            start_trees = 0
                        for target_trees in (50, 100, 150, 200):
                            if target_trees <= start_trees:
                                continue
                            if self._check_control(run_id, state, ctrl) != "CONTINUE":
                                return
                            est.set_params(n_estimators=target_trees)
                            est.fit(X_tr_p, y_tr)
                            self._save_checkpoint(
                                run_id, state, f"{chunk_prefix}t{target_trees}",
                                {"est": est, "n_trees": target_trees}, splits_sha,
                            )
                    else:
                        est = self._fit_classifier(model_name, X_tr_p, y_tr, seed + fold_idx)

                    va_prob = est.predict_proba(X_va_p)[:, 1]
                    oof_probs[va_idx] = va_prob
                    if len(np.unique(y_va)) == 2:
                        fold_aucs.append(float(roc_auc_score(y_va, va_prob)))

                    done_units += 1
                    state["progress_pct"] = round(min(92.0, (done_units / total_units) * 100.0), 1)
                    self._save_checkpoint(
                        run_id, state, f"oof_clf_{model_name}_f{fold_idx}",
                        {"oof_probs": oof_probs, "fold_aucs": fold_aucs}, splits_sha,
                    )
                    self._save_checkpoint(run_id, state, step_key, {"done": True}, splits_sha)

                if model_name not in state["classification_results"]:
                    preds = (oof_probs >= 0.5).astype(int)
                    metrics = {
                        "model": model_name,
                        "roc_auc": round(float(roc_auc_score(y_prog_pool, oof_probs)), 4),
                        "pr_auc": round(float(average_precision_score(y_prog_pool, oof_probs)), 4),
                        "f1": round(float(f1_score(y_prog_pool, preds, zero_division=0)), 4),
                        "balanced_accuracy": round(float(balanced_accuracy_score(y_prog_pool, preds)), 4),
                        "brier_score": round(float(brier_score_loss(y_prog_pool, oof_probs)), 4),
                        "fold_roc_auc_mean": round(float(np.mean(fold_aucs)), 4) if fold_aucs else None,
                        "fold_roc_auc_std": round(float(np.std(fold_aucs)), 4) if fold_aucs else None,
                    }
                    state["classification_results"][model_name] = metrics
                    self._log(
                        run_id, state,
                        f"[Classifier CV] {model_name}: OOF AUC={metrics['roc_auc']}, "
                        f"fold={metrics['fold_roc_auc_mean']}±{metrics['fold_roc_auc_std']}, Brier={metrics['brier_score']}",
                    )

            # 2) Patient-Grouped Survival Models with Standardized Estimands
            for model_name, scale_num in surv_specs:
                state["current_stage"] = "Training Survival Models (Standardized Horizons)"
                state["current_model"] = model_name
                oof_risk = np.zeros(len(X_pool), dtype=float)
                oof_surv = np.ones((len(X_pool), len(horizons)), dtype=float)
                fold_cs: List[float] = []
                prev_surv = self._load_latest_checkpoint(run_id, state, f"oof_surv_{model_name}", splits_sha)
                if prev_surv is not None:
                    oof_risk = prev_surv["oof_risk"]
                    oof_surv = prev_surv["oof_surv"]
                    fold_cs = list(prev_surv.get("fold_cs", []))

                for fold_idx, (tr_idx, va_idx) in enumerate(cv_folds):
                    step_key = f"fold_surv_{model_name}_f{fold_idx}"
                    if step_key in state["completed_steps"]:
                        continue
                    if self._check_control(run_id, state, ctrl) != "CONTINUE":
                        return

                    state["current_fold"] = f"{fold_idx + 1}/{len(cv_folds)}"
                    self._save_state(run_id, state)

                    X_tr_raw, X_va_raw = X_pool.iloc[tr_idx], X_pool.iloc[va_idx]
                    kept_f, _ = self._select_fold_features(X_tr_raw, y_days_pool[tr_idx])
                    pre = self._build_preprocessor(X_tr_raw[kept_f], scale_numeric=scale_num)
                    X_tr_p = pre.fit_transform(X_tr_raw[kept_f])
                    X_va_p = pre.transform(X_va_raw[kept_f])

                    est = self._fit_survival_model(
                        model_name, X_tr_p, y_days_pool[tr_idx], y_prog_pool[tr_idx], seed + fold_idx
                    )
                    r_va = est.predict_risk(X_va_p)
                    s_va = est.predict_survival_probabilities(X_va_p, horizons)
                    oof_risk[va_idx] = r_va
                    oof_surv[va_idx, :] = s_va
                    fc = harrell_c_index_fast(y_days_pool[va_idx], r_va, y_prog_pool[va_idx])
                    if fc is not None:
                        fold_cs.append(fc)

                    done_units += 1
                    state["progress_pct"] = round(min(92.0, (done_units / total_units) * 100.0), 1)
                    self._save_checkpoint(
                        run_id, state, f"oof_surv_{model_name}_f{fold_idx}",
                        {"oof_risk": oof_risk, "oof_surv": oof_surv, "fold_cs": fold_cs}, splits_sha,
                    )
                    self._save_checkpoint(run_id, state, step_key, {"done": True}, splits_sha)

                if model_name not in state["survival_results"]:
                    metrics = self._evaluate_survival_predictions(
                        train_times=y_days_pool,
                        train_events=y_prog_pool,
                        eval_times=y_days_pool,
                        eval_events=y_prog_pool,
                        risk_scores=oof_risk,
                        surv_matrix=oof_surv,
                        horizons=horizons,
                        tau=tau,
                        groups_eval=groups_tr_pool,
                        landmark_eval=lm_pool,
                    )
                    metrics["model"] = model_name
                    metrics["fold_c_index_mean"] = round(float(np.mean(fold_cs)), 4) if fold_cs else None
                    metrics["fold_c_index_std"] = round(float(np.std(fold_cs)), 4) if fold_cs else None
                    metrics["estimand"] = (
                        "RSF S(t|x)" if model_name == "RandomSurvivalForest"
                        else "CoxPH Breslow S(t|x)" if model_name == "CoxPH_Ridge"
                        else ("XGBoost Cox Breslow S(t|x)" if HAS_XGB else "GBDT Proxy Breslow S(t|x)")
                    )
                    state["survival_results"][model_name] = metrics
                    self._log(
                        run_id, state,
                        f"[Survival CV] {model_name}: C={metrics['harrell_c_index']}, "
                        f"IPCW-C={metrics['ipcw_c_index']}, IBS={metrics['integrated_brier_score']}, "
                        f"Pat-C={metrics['patient_level_c_index']}",
                    )

            if self._check_control(run_id, state, ctrl) != "CONTINUE":
                return

            # 3) Select Best Models Strictly on Train-Pool Patient-Grouped CV
            state["current_stage"] = "Unseen-Patient Test Evaluation & Reporting"
            state["current_model"] = None
            state["current_fold"] = None
            self._save_state(run_id, state)

            best_clf = dict(max(
                state["classification_results"].values(),
                key=lambda m: (m["roc_auc"], -m["brier_score"], m["pr_auc"]),
            ))
            best_surv = dict(max(
                state["survival_results"].values(),
                key=lambda m: (
                    m["ipcw_c_index"] if m.get("ipcw_c_index") is not None else (m.get("harrell_c_index") or 0.0),
                    -(m["integrated_brier_score"] if m.get("integrated_brier_score") is not None else 1.0),
                ),
            ))

            # Fit selected models on TRAIN POOL ONLY to evaluate UNSEEN TEST PATIENTS
            kept_pool, dropped_pool = self._select_fold_features(X_pool, y_days_pool)
            clf_pre = self._build_preprocessor(X_pool[kept_pool], scale_numeric=(best_clf["model"] == "LogisticRegression_L2"))
            X_clf_tr = clf_pre.fit_transform(X_pool[kept_pool])
            final_clf = self._fit_classifier(best_clf["model"], X_clf_tr, y_prog_pool, seed)

            surv_pre = self._build_preprocessor(X_pool[kept_pool], scale_numeric=(best_surv["model"] != "RandomSurvivalForest"))
            X_surv_tr = surv_pre.fit_transform(X_pool[kept_pool])
            final_surv = self._fit_survival_model(best_surv["model"], X_surv_tr, y_days_pool, y_prog_pool, seed)

            test_clf_eval = None
            test_surv_eval = None
            if X_test is not None and len(X_test) > 0:
                if len(np.unique(y_prog_test)) == 2:
                    X_clf_te = clf_pre.transform(X_test[kept_pool])
                    te_probs = final_clf.predict_proba(X_clf_te)[:, 1]
                    test_clf_eval = {
                        "roc_auc": round(float(roc_auc_score(y_prog_test, te_probs)), 4),
                        "pr_auc": round(float(average_precision_score(y_prog_test, te_probs)), 4),
                        "brier_score": round(float(brier_score_loss(y_prog_test, te_probs)), 4),
                        "test_patients": split_summary["test_patients"],
                        "test_rows": len(X_test),
                    }
                    best_clf["test_roc_auc"] = test_clf_eval["roc_auc"]
                    best_clf["test_pr_auc"] = test_clf_eval["pr_auc"]
                    best_clf["test_brier_score"] = test_clf_eval["brier_score"]
                    best_clf["test_patient_count"] = test_clf_eval["test_patients"]

                X_surv_te = surv_pre.transform(X_test[kept_pool])
                te_risk = final_surv.predict_risk(X_surv_te)
                te_surv = final_surv.predict_survival_probabilities(X_surv_te, horizons)
                test_surv_eval = self._evaluate_survival_predictions(
                    train_times=y_days_pool,
                    train_events=y_prog_pool,
                    eval_times=y_days_test,
                    eval_events=y_prog_test,
                    risk_scores=te_risk,
                    surv_matrix=te_surv,
                    horizons=horizons,
                    tau=tau,
                    groups_eval=groups_test,
                    landmark_eval=lm_test,
                )
                self._log(
                    run_id, state,
                    f"[Unseen Test] {split_summary['test_patients']} patients | "
                    f"Clf AUC={test_clf_eval['roc_auc'] if test_clf_eval else 'N/A'} | "
                    f"Surv C={test_surv_eval['harrell_c_index']} | IPCW-C={test_surv_eval['ipcw_c_index']} | "
                    f"IBS={test_surv_eval['integrated_brier_score']}",
                )

            bundle_path = os.path.join(self._run_dir(run_id), "models", f"novartis_best_model_bundle_{run_id}.joblib")
            bundle_sha = atomic_joblib_dump({
                "run_id": run_id,
                "dataset_id": state["dataset_id"],
                "dataset_sha256": state.get("dataset_sha256", ""),
                "features": kept_pool,
                "excluded_columns": excluded_cols + dropped_pool,
                "horizons_days": [float(round(h, 1)) for h in horizons],
                "tau_days": float(round(tau, 1)),
                "best_classifier": {"preprocessor": clf_pre, "model": final_clf, "cv_metrics": best_clf, "test_metrics": test_clf_eval},
                "best_survival": {"preprocessor": surv_pre, "model": final_surv, "cv_metrics": best_surv, "test_metrics": test_surv_eval},
                "clinical_validity_note": CLINICAL_VALIDITY_DISCLAIMER,
            }, bundle_path)

            state["best_models"] = {
                "best_classifier": best_clf,
                "best_survival": best_surv,
                "test_classifier_metrics": test_clf_eval,
                "test_survival_metrics": test_surv_eval,
                "bundle_path": bundle_path,
                "bundle_sha256": bundle_sha,
            }

            report_json_path = os.path.join(self._run_dir(run_id), "reports", f"training_report_{run_id}.json")
            report_pdf_path = os.path.join(self._run_dir(run_id), "reports", f"training_report_{run_id}.pdf")
            atomic_write_json(report_json_path, {
                "project": "Novartis Breast Cancer Progression Prediction",
                "run_id": run_id,
                "dataset_id": state["dataset_id"],
                "dataset_sha256": state.get("dataset_sha256", ""),
                "generated_at": utc_now_iso(),
                "disclaimer": CLINICAL_VALIDITY_DISCLAIMER,
                "cohort_summary": val,
                "split_summary": split_summary,
                "excluded_columns": excluded_cols + dropped_pool,
                "classification_leaderboard": sorted(state["classification_results"].values(), key=lambda x: x["roc_auc"], reverse=True),
                "survival_leaderboard": sorted(
                    state["survival_results"].values(),
                    key=lambda x: x.get("ipcw_c_index") if x.get("ipcw_c_index") is not None else (x.get("harrell_c_index") or 0.0),
                    reverse=True,
                ),
                "best_models": {
                    "best_classifier": best_clf,
                    "best_survival": best_surv,
                    "test_classifier_metrics": test_clf_eval,
                    "test_survival_metrics": test_surv_eval,
                    "bundle_sha256": bundle_sha,
                },
            })
            self._generate_pdf_report(report_pdf_path, state)

            state["report_paths"] = {"json": report_json_path, "pdf": report_pdf_path}
            state["progress_pct"] = 100.0
            state["status"] = "COMPLETED"
            state["current_stage"] = "Completed"
            self._log(
                run_id, state,
                f"Completed! Best Clf={best_clf['model']} (CV AUC={best_clf['roc_auc']}), "
                f"Best Surv={best_surv['model']} (CV C={best_surv['harrell_c_index']}, IPCW-C={best_surv['ipcw_c_index']})."
            )
        except Exception as exc:
            state["status"] = "FAILED"
            state["error"] = f"{type(exc).__name__}: {exc}"
            self._log(run_id, state, f"ERROR: {state['error']}")

    def _generate_pdf_report(self, pdf_path: str, state: dict) -> None:
        doc = SimpleDocTemplate(pdf_path, pagesize=letter)
        styles = getSampleStyleSheet()
        v = state["validation"]
        sp = state.get("split_summary", {})
        elems = [
            Paragraph("Novartis Breast Cancer Progression Prediction — Validation Report", styles["Title"]),
            Spacer(1, 6),
            Paragraph(CLINICAL_VALIDITY_DISCLAIMER, styles["Italic"]),
            Spacer(1, 8),
            Paragraph(f"Run ID: {state['run_id']} | Dataset ID: {state['dataset_id']}", styles["Normal"]),
            Paragraph(f"Generated: {utc_now_iso()} | Split Mode: {sp.get('mode', 'N/A')} | Patient Overlap: {sp.get('patient_overlap_count', 'N/A')}", styles["Normal"]),
            Spacer(1, 10),
            Paragraph("1. Cohort Breakdown (Patients vs Observations)", styles["Heading2"]),
            Paragraph(
                f"Unique Patients: {v.get('n_unique_patients', 'N/A')} "
                f"(Events: {v.get('n_patient_events', 'N/A')}, Censored: {v.get('n_patient_censored', 'N/A')}) | "
                f"Valid Observations/Rows: {v['valid_rows']} (Events: {v.get('n_events', v['progress_positive_count'])}, "
                f"Censored: {v.get('n_censored', v['progress_negative_count'])}) | "
                f"Samples: {v.get('n_samples', v['valid_rows'])} | Landmarks: {v.get('n_landmarks', 1)}",
                styles["Normal"],
            ),
            Spacer(1, 10),
            Paragraph("2. Progression Classifiers (Patient-Grouped CV)", styles["Heading2"]),
        ]
        clf_rows = [["Model", "OOF AUC", "Fold AUC (Mean±SD)", "PR-AUC", "F1", "Brier"]]
        for m in sorted(state["classification_results"].values(), key=lambda x: x["roc_auc"], reverse=True):
            fold_s = f"{m.get('fold_roc_auc_mean')}±{m.get('fold_roc_auc_std')}"
            clf_rows.append([m["model"], m["roc_auc"], fold_s, m["pr_auc"], m["f1"], m["brier_score"]])
        t1 = Table(clf_rows)
        t1.setStyle(TableStyle([
            ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#0460A9")),
            ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
            ("GRID", (0, 0), (-1, -1), 0.5, colors.grey),
        ]))
        elems.extend([t1, Spacer(1, 10), Paragraph("3. Survival Models (Standardized Horizons & IPCW Metrics)", styles["Heading2"])])

        surv_rows = [["Model", "Harrell C", "IPCW C", "Pat C", "IBS", "Low KM", "High KM"]]
        for m in sorted(state["survival_results"].values(), key=lambda x: x.get("c_index", 0), reverse=True):
            surv_rows.append([
                m["model"], m.get("harrell_c_index"), m.get("ipcw_c_index"),
                m.get("patient_level_c_index"), m.get("integrated_brier_score"),
                m.get("low_risk_tertile_prog_rate"), m.get("high_risk_tertile_prog_rate"),
            ])
        t2 = Table(surv_rows)
        t2.setStyle(TableStyle([
            ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#E74A21")),
            ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
            ("GRID", (0, 0), (-1, -1), 0.5, colors.grey),
        ]))
        elems.extend([
            t2,
            Spacer(1, 10),
            Paragraph("4. Unseen-Patient Test Summary", styles["Heading2"]),
            Paragraph(
                f"Test Patients: {sp.get('test_patients', 0)} ({sp.get('test_rows', 0)} rows) | "
                f"Best Classifier Test AUC: {(state['best_models'].get('test_classifier_metrics') or {}).get('roc_auc', 'N/A')} | "
                f"Best Survival Test IPCW-C: {(state['best_models'].get('test_survival_metrics') or {}).get('ipcw_c_index', 'N/A')}",
                styles["Normal"],
            ),
        ])
        doc.build(elems)
