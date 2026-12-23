import io
import os
import re
import json
import uuid
import shutil
import zipfile
import hashlib
import threading
from datetime import datetime, timezone

import joblib
import numpy as np
import pandas as pd
from scipy.optimize import minimize
from sklearn.compose import ColumnTransformer
from sklearn.ensemble import (
    RandomForestClassifier,
    HistGradientBoostingClassifier,
    GradientBoostingRegressor,
)
from sklearn.impute import SimpleImputer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import (
    roc_auc_score,
    average_precision_score,
    f1_score,
    balanced_accuracy_score,
    brier_score_loss,
    mean_absolute_error,
)
from sklearn.model_selection import StratifiedKFold
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import OneHotEncoder, StandardScaler
from sklearn.utils.class_weight import compute_class_weight
from reportlab.lib.pagesizes import letter
from reportlab.platypus import SimpleDocTemplate, Paragraph, Spacer, Table, TableStyle
from reportlab.lib.styles import getSampleStyleSheet
from reportlab.lib import colors

try:
    import xgboost as xgb
    HAS_XGB = True
except ImportError:
    HAS_XGB = False

try:
    from sksurv.ensemble import RandomSurvivalForest
    from sksurv.util import Surv
    HAS_SKSURV = True
except ImportError:
    HAS_SKSURV = False

SAFE_ID_RE = re.compile(r"^[a-zA-Z0-9_-]{3,80}$")
MAX_ZIP_UNCOMPRESSED_BYTES = 512 * 1024 * 1024  # 512 MB safety ceiling


def validate_safe_id(identifier: str, label: str = "id") -> str:
    if not identifier or not SAFE_ID_RE.match(identifier):
        raise ValueError(f"Invalid {label}: '{identifier}'.")
    return identifier


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def ts_slug() -> str:
    return datetime.now(timezone.utc).strftime("%Y%m%d_%H%M%S")


def atomic_write_json(path: str, data: dict) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.{uuid.uuid4().hex[:8]}.tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2, default=str)
    os.replace(tmp, path)


def atomic_joblib_dump(obj, path: str) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.{uuid.uuid4().hex[:8]}.tmp"
    joblib.dump(obj, tmp, compress=3)
    os.replace(tmp, path)


def harrell_c_index(event_times, predicted_risk, event_observed) -> float:
    t = np.asarray(event_times, dtype=float)
    r = np.asarray(predicted_risk, dtype=float)
    e = np.asarray(event_observed, dtype=int)
    concordant = 0.0
    permissible = 0.0
    n = len(t)
    for i in range(n):
        if e[i] != 1:
            continue
        for j in range(n):
            if i == j:
                continue
            if t[i] < t[j] or (t[i] == t[j] and e[j] == 0):
                permissible += 1.0
                if r[i] > r[j]:
                    concordant += 1.0
                elif r[i] == r[j]:
                    concordant += 0.5
    return concordant / permissible if permissible > 0 else 0.5


class RidgeCoxPH:
    """L2-regularized Cox Proportional Hazards model (Breslow partial likelihood)."""

    def __init__(self, alpha=0.25, max_iter=200):
        self.alpha = alpha
        self.max_iter = max_iter
        self.coef_ = None
        self.baseline_times_ = None
        self.baseline_cum_hazard_ = None

    def fit(self, X, durations, events):
        X = np.asarray(X, dtype=float)
        t = np.asarray(durations, dtype=float)
        e = np.asarray(events, dtype=int)
        order = np.argsort(-t, kind="mergesort")
        X_s, t_s, e_s = X[order], t[order], e[order]
        n, p = X_s.shape
        n_events = max(int(np.sum(e_s)), 1)

        def neg_ll_grad(beta):
            eta = np.clip(X_s @ beta, -25.0, 25.0)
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
            return nll, grad

        res = minimize(
            neg_ll_grad,
            np.zeros(p),
            jac=True,
            method="L-BFGS-B",
            options={"maxiter": self.max_iter},
        )
        self.coef_ = res.x

        eta = np.clip(X_s @ self.coef_, -25.0, 25.0)
        exp_eta = np.exp(eta)
        risk_sum = np.cumsum(exp_eta)
        for k in range(n - 2, -1, -1):
            if t_s[k] == t_s[k + 1]:
                risk_sum[k] = risk_sum[k + 1]
        t_asc, e_asc, rs_asc = t_s[::-1], e_s[::-1], risk_sum[::-1]
        unique_times = np.unique(t_asc[e_asc == 1])
        h0, cum = [], 0.0
        for ut in unique_times:
            mask = (t_asc == ut) & (e_asc == 1)
            cum += np.sum(mask) / max(rs_asc[mask][0], 1e-12)
            h0.append(cum)
        self.baseline_times_ = unique_times
        self.baseline_cum_hazard_ = np.array(h0)
        return self

    def predict_risk(self, X):
        X = np.asarray(X, dtype=float)
        return np.exp(np.clip(X @ self.coef_, -25.0, 25.0))

    def predict_progression_prob_at(self, X, horizon_days=365.0):
        risk = self.predict_risk(X)
        if len(self.baseline_times_) == 0:
            return np.zeros(len(risk))
        idx = np.searchsorted(self.baseline_times_, horizon_days, side="right") - 1
        h0 = self.baseline_cum_hazard_[idx] if idx >= 0 else 0.0
        return 1.0 - np.exp(-h0 * risk)

    def predict_expected_days(self, X):
        risk = self.predict_risk(X)
        if len(self.baseline_times_) < 2:
            return np.full(len(risk), 365.0)
        dt = np.diff(np.concatenate(([0.0], self.baseline_times_)))
        surv_matrix = np.exp(-np.outer(risk, self.baseline_cum_hazard_))
        return np.sum(surv_matrix * dt[None, :], axis=1)


class SurvivalGradientRiskProxy:
    """Uses XGBoost survival:cox when installed, or HistGradientBoosting + event-time regression."""

    def __init__(self, use_xgb=True, random_state=42):
        self.use_xgb = use_xgb and HAS_XGB
        self.random_state = random_state
        self.clf_ = None
        self.reg_ = None
        self.xgb_cox_ = None

    def fit(self, X, durations, events):
        X = np.asarray(X, dtype=float)
        t = np.asarray(durations, dtype=float)
        e = np.asarray(events, dtype=int)
        if self.use_xgb:
            y_cox = np.where(e == 1, t, -np.maximum(t, 1e-3))
            self.xgb_cox_ = xgb.XGBRegressor(
                objective="survival:cox",
                eval_metric="cox-nloglik",
                n_estimators=150,
                max_depth=4,
                learning_rate=0.05,
                subsample=0.8,
                random_state=self.random_state,
            )
            self.xgb_cox_.fit(X, y_cox)
            mask = e == 1
            if np.sum(mask) >= 10:
                self.reg_ = GradientBoostingRegressor(random_state=self.random_state).fit(
                    X[mask], np.log1p(t[mask])
                )
        else:
            self.clf_ = HistGradientBoostingClassifier(
                max_iter=120, learning_rate=0.06, max_depth=4, random_state=self.random_state
            ).fit(X, e)
            mask = e == 1
            if np.sum(mask) >= 10:
                self.reg_ = GradientBoostingRegressor(
                    n_estimators=120, learning_rate=0.05, max_depth=3, random_state=self.random_state
                ).fit(X[mask], np.log1p(t[mask]))
        return self

    def predict_risk(self, X):
        X = np.asarray(X, dtype=float)
        if self.xgb_cox_ is not None:
            return self.xgb_cox_.predict(X)
        p_prog = self.clf_.predict_proba(X)[:, 1]
        if self.reg_ is not None:
            pred_days = np.expm1(np.clip(self.reg_.predict(X), 0.0, 10.0))
            return (p_prog + 1e-3) / np.maximum(pred_days, 1.0)
        return p_prog

    def predict_expected_days(self, X):
        if self.reg_ is not None:
            return np.expm1(np.clip(self.reg_.predict(X), 0.0, 10.0))
        return np.full(len(X), 365.0)


class RandomSurvivalForestWrapper:
    def __init__(self, random_state=42):
        self.random_state = random_state
        self.rsf_ = None

    def fit(self, X, durations, events):
        y_struct = Surv.from_arrays(event=events.astype(bool), time=durations.astype(float))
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
        return self.rsf_.predict(X)

    def predict_expected_days(self, X):
        surv_fns = self.rsf_.predict_survival_function(X)
        days = []
        for fn in surv_fns:
            dt = np.diff(np.concatenate(([0.0], fn.x)))
            days.append(float(np.sum(fn.y * dt)))
        return np.array(days)


class NovartisDatasetManager:
    ID_CANDIDATES = {"USUBJID", "SUBJID", "PATID", "PATIENT_ID", "SUBJECT_ID", "ID"}

    def __init__(self, workspace_dir: str):
        self.workspace_dir = workspace_dir
        self.datasets_dir = os.path.join(workspace_dir, "datasets")
        os.makedirs(self.datasets_dir, exist_ok=True)

    def list_datasets(self):
        items = []
        for d in sorted(os.listdir(self.datasets_dir), reverse=True):
            mp = os.path.join(self.datasets_dir, d, "manifest.json")
            if os.path.exists(mp):
                with open(mp, "r", encoding="utf-8") as f:
                    items.append(json.load(f))
        return items

    def get_dataset(self, dataset_id: str) -> dict:
        validate_safe_id(dataset_id, "dataset_id")
        mp = os.path.join(self.datasets_dir, dataset_id, "manifest.json")
        if not os.path.exists(mp):
            raise FileNotFoundError(f"Dataset {dataset_id} not found.")
        with open(mp, "r", encoding="utf-8") as f:
            return json.load(f)

    def ingest_upload(self, filename: str, raw_bytes: bytes) -> dict:
        sha256 = hashlib.sha256(raw_bytes).hexdigest()
        dataset_id = f"ds_{ts_slug()}_{uuid.uuid4().hex[:6]}"
        ds_dir = os.path.join(self.datasets_dir, dataset_id)
        os.makedirs(ds_dir, exist_ok=False)

        safe_filename = os.path.basename(filename or "dataset.csv")
        ext = os.path.splitext(safe_filename)[1].lower()
        raw_path = os.path.join(ds_dir, f"upload{ext}")
        with open(raw_path, "wb") as f:
            f.write(raw_bytes)

        csv_path = os.path.join(ds_dir, "validated_dataset.csv")
        extracted_name = safe_filename

        if ext == ".zip":
            with zipfile.ZipFile(io.BytesIO(raw_bytes), "r") as zf:
                csv_members = [
                    m for m in zf.infolist()
                    if not m.is_dir()
                    and m.filename.lower().endswith(".csv")
                    and not os.path.basename(m.filename).startswith("._")
                    and "__MACOSX" not in m.filename
                ]
                if not csv_members:
                    raise ValueError("ZIP archive contains no CSV file.")
                target_member = max(csv_members, key=lambda m: m.file_size)
                if target_member.file_size > MAX_ZIP_UNCOMPRESSED_BYTES:
                    raise ValueError("CSV inside ZIP exceeds 512 MB safety limit.")
                norm_name = os.path.normpath(target_member.filename)
                if norm_name.startswith("..") or os.path.isabs(norm_name):
                    raise ValueError("Unsafe path detected inside ZIP archive.")
                extracted_name = os.path.basename(target_member.filename)
                with zf.open(target_member) as src, open(csv_path, "wb") as dst:
                    shutil.copyfileobj(src, dst)
        elif ext == ".csv":
            with open(csv_path, "wb") as f:
                f.write(raw_bytes)
        else:
            raise ValueError(f"Unsupported file type '{ext}'. Upload a .csv or .zip file.")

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

    def validate_csv(self, csv_path: str) -> dict:
        df = pd.read_csv(csv_path)
        if df.empty:
            raise ValueError("Dataset is empty.")

        cols_upper = {c.upper(): c for c in df.columns}
        if "PROGRESS" not in cols_upper:
            raise ValueError("Missing required target column 'PROGRESS'.")
        if "PROGRESSDAY" not in cols_upper:
            raise ValueError("Missing required target column 'PROGRESSDAY'.")

        prog_col = cols_upper["PROGRESS"]
        day_col = cols_upper["PROGRESSDAY"]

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
                f"Both PROGRESS=1 and PROGRESS=0 need >=5 samples (got pos={n_pos}, neg={n_neg})."
            )

        cleaned_path = os.path.join(os.path.dirname(csv_path), "cleaned_dataset.csv")
        df_clean.to_csv(cleaned_path, index=False)

        id_cols = [c for c in df_clean.columns if c.upper() in self.ID_CANDIDATES]
        feature_cols = [c for c in df_clean.columns if c not in {prog_col, day_col, *id_cols}]
        if not feature_cols:
            raise ValueError("No predictor feature columns found besides targets/IDs.")

        num_cols = [c for c in feature_cols if pd.api.types.is_numeric_dtype(df_clean[c])]
        cat_cols = [c for c in feature_cols if c not in num_cols]

        return {
            "valid": True,
            "total_raw_rows": int(len(df)),
            "valid_rows": int(len(df_clean)),
            "dropped_invalid_target_rows": dropped_rows,
            "progress_col": prog_col,
            "progressday_col": day_col,
            "id_cols": id_cols,
            "n_features": len(feature_cols),
            "n_numeric_features": len(num_cols),
            "n_categorical_features": len(cat_cols),
            "progress_positive_count": n_pos,
            "progress_negative_count": n_neg,
            "progress_rate": round(n_pos / len(df_clean), 4),
            "progressday_min": float(df_clean[day_col].min()),
            "progressday_median": float(df_clean[day_col].median()),
            "progressday_max": float(df_clean[day_col].max()),
            "cleaned_csv_path": cleaned_path,
        }


class NovartisTrainingEngine:
    def __init__(self, workspace_dir: str):
        self.workspace_dir = workspace_dir
        self.runs_dir = os.path.join(workspace_dir, "runs")
        os.makedirs(self.runs_dir, exist_ok=True)
        self._active_lock = threading.Lock()
        self._active_threads = {}
        self._controls = {}
        self._recover_interrupted_runs()

    def _recover_interrupted_runs(self):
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
        return os.path.join(self.runs_dir, run_id)

    def list_runs(self):
        runs = []
        for r in sorted(os.listdir(self.runs_dir), reverse=True):
            sp = os.path.join(self.runs_dir, r, "state.json")
            if os.path.exists(sp):
                with open(sp, "r", encoding="utf-8") as f:
                    runs.append(json.load(f))
        return runs

    def _load_state(self, run_id: str) -> dict:
        path = os.path.join(self._run_dir(run_id), "state.json")
        if not os.path.exists(path):
            raise FileNotFoundError(f"Run {run_id} not found.")
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)

    def _save_state(self, run_id: str, state: dict) -> None:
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
            "cleaned_csv_path": manifest["validation"]["cleaned_csv_path"],
            "validation": manifest["validation"],
            "config": {"n_splits": n_splits, "random_state": int(random_state)},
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

    def _build_preprocessor(self, X_df, scale_numeric=False):
        num_cols = [c for c in X_df.columns if pd.api.types.is_numeric_dtype(X_df[c])]
        cat_cols = [c for c in X_df.columns if c not in num_cols]
        num_steps = [("imputer", SimpleImputer(strategy="median"))]
        if scale_numeric:
            num_steps.append(("scaler", StandardScaler()))
        num_pipe = Pipeline(num_steps)
        cat_pipe = Pipeline([
            ("imputer", SimpleImputer(strategy="most_frequent")),
            ("ohe", OneHotEncoder(handle_unknown="ignore", sparse_output=False)),
        ])
        return ColumnTransformer(
            transformers=[("num", num_pipe, num_cols), ("cat", cat_pipe, cat_cols)],
            remainder="drop",
        )

    def _check_control(self, run_id, state, ctrl):
        if ctrl["stop"].is_set():
            state["status"] = "STOPPED"
            self._log(run_id, state, "Stop signal received. Checkpoint preserved; halting safely.")
            return "STOP"
        if ctrl["pause"].is_set():
            state["status"] = "PAUSED"
            self._log(run_id, state, "Pause signal received. Checkpoint saved; training paused.")
            return "PAUSE"
        return "CONTINUE"

    def _save_checkpoint(self, run_id, state, step_key, payload):
        ckpt_idx = len(state["checkpoints"]) + 1
        ckpt_filename = f"ckpt_{ckpt_idx:04d}_{step_key}.joblib"
        ckpt_path = os.path.join(self._run_dir(run_id), "checkpoints", ckpt_filename)
        atomic_joblib_dump(payload, ckpt_path)
        state["checkpoints"].append({"step_key": step_key, "file": ckpt_filename, "saved_at": utc_now_iso()})
        if step_key not in state["completed_steps"]:
            state["completed_steps"].append(step_key)
        self._save_state(run_id, state)

    def _load_latest_checkpoint(self, run_id, state, prefix):
        matches = [c for c in state["checkpoints"] if c["step_key"].startswith(prefix)]
        if not matches:
            return None
        latest = matches[-1]
        path = os.path.join(self._run_dir(run_id), "checkpoints", latest["file"])
        return joblib.load(path)

    def _balanced_dict(self, y):
        classes = np.array([0, 1])
        weights = compute_class_weight("balanced", classes=classes, y=y)
        return {0: float(weights[0]), 1: float(weights[1])}

    def _execute_run(self, run_id, ctrl):
        state = self._load_state(run_id)
        try:
            state["status"] = "RUNNING"
            state["error"] = None
            resuming = len(state["completed_steps"]) > 0
            self._log(run_id, state, f"{'Resuming' if resuming else 'Starting'} Novartis ML training run {run_id}.")

            val = state["validation"]
            df = pd.read_csv(state["cleaned_csv_path"])
            prog_col = val["progress_col"]
            day_col = val["progressday_col"]
            id_cols = val["id_cols"]

            candidate_cols = [c for c in df.columns if c not in {prog_col, day_col, *id_cols}]
            kept_cols, dropped_cols = [], []
            for c in candidate_cols:
                if df[c].isna().mean() > 0.95 or df[c].nunique(dropna=True) <= 1:
                    dropped_cols.append(c)
                else:
                    kept_cols.append(c)

            X = df[kept_cols].copy()
            y_prog = df[prog_col].to_numpy(dtype=int)
            y_days = df[day_col].to_numpy(dtype=float)

            if "prep_done" not in state["completed_steps"]:
                state["current_stage"] = "Preprocessing & CV Split"
                self._log(run_id, state, f"Features retained: {len(kept_cols)} (dropped {len(dropped_cols)} sparse/constant cols).")
                self._save_checkpoint(run_id, state, "prep_done", {"kept_cols": kept_cols, "dropped_cols": dropped_cols})

            n_splits = min(state["config"]["n_splits"], int(np.bincount(y_prog).min()))
            n_splits = max(n_splits, 2)
            skf = StratifiedKFold(n_splits=n_splits, shuffle=True, random_state=state["config"]["random_state"])
            splits = list(skf.split(X, y_prog))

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

            total_units = (len(clf_specs) + len(surv_specs)) * n_splits + 2
            done_units = len([s for s in state["completed_steps"] if s.startswith("fold_")])

            for model_name, scale_num in clf_specs:
                state["current_stage"] = "Training Progression Classifiers (PROGRESS)"
                state["current_model"] = model_name
                oof_probs = np.zeros(len(df), dtype=float)
                prev_oof = self._load_latest_checkpoint(run_id, state, f"oof_clf_{model_name}")
                if prev_oof is not None:
                    oof_probs = prev_oof["oof_probs"]

                for fold_idx, (tr_idx, va_idx) in enumerate(splits):
                    step_key = f"fold_clf_{model_name}_f{fold_idx}"
                    if step_key in state["completed_steps"]:
                        continue
                    if self._check_control(run_id, state, ctrl) != "CONTINUE":
                        return

                    state["current_fold"] = f"{fold_idx + 1}/{n_splits}"
                    self._save_state(run_id, state)

                    X_tr, X_va = X.iloc[tr_idx], X.iloc[va_idx]
                    y_tr = y_prog[tr_idx]
                    pre = self._build_preprocessor(X_tr, scale_numeric=scale_num)
                    X_tr_p = pre.fit_transform(X_tr)
                    X_va_p = pre.transform(X_va)

                    if model_name == "LogisticRegression_L2":
                        est = LogisticRegression(max_iter=1000, class_weight=self._balanced_dict(y_tr), random_state=42)
                        est.fit(X_tr_p, y_tr)
                    elif model_name == "RandomForest_Incremental":
                        chunk_prefix = f"chunk_{step_key}_"
                        chunk_ckpt = self._load_latest_checkpoint(run_id, state, chunk_prefix)
                        if chunk_ckpt is not None:
                            est, start_trees = chunk_ckpt["est"], chunk_ckpt["n_trees"]
                        else:
                            est = RandomForestClassifier(
                                n_estimators=0,
                                warm_start=True,
                                max_depth=8,
                                class_weight=self._balanced_dict(y_tr),
                                random_state=42,
                                n_jobs=-1,
                            )
                            start_trees = 0
                        for target_trees in [50, 100, 150, 200]:
                            if target_trees <= start_trees:
                                continue
                            if self._check_control(run_id, state, ctrl) != "CONTINUE":
                                return
                            est.set_params(n_estimators=target_trees)
                            est.fit(X_tr_p, y_tr)
                            self._save_checkpoint(run_id, state, f"{chunk_prefix}t{target_trees}", {"est": est, "n_trees": target_trees})
                    elif HAS_XGB:
                        pos_w = max((y_tr == 0).sum() / max((y_tr == 1).sum(), 1), 1.0)
                        est = xgb.XGBClassifier(
                            n_estimators=150,
                            max_depth=4,
                            learning_rate=0.05,
                            subsample=0.85,
                            colsample_bytree=0.85,
                            scale_pos_weight=pos_w,
                            eval_metric="logloss",
                            random_state=42,
                        )
                        est.fit(X_tr_p, y_tr)
                    else:
                        est = HistGradientBoostingClassifier(max_iter=120, learning_rate=0.06, max_depth=5, random_state=42)
                        est.fit(X_tr_p, y_tr)

                    oof_probs[va_idx] = est.predict_proba(X_va_p)[:, 1]
                    done_units += 1
                    state["progress_pct"] = round(min(95.0, (done_units / total_units) * 100.0), 1)
                    self._save_checkpoint(run_id, state, f"oof_clf_{model_name}_f{fold_idx}", {"oof_probs": oof_probs})
                    self._save_checkpoint(run_id, state, step_key, {"done": True})

                if model_name not in state["classification_results"]:
                    preds = (oof_probs >= 0.5).astype(int)
                    metrics = {
                        "model": model_name,
                        "roc_auc": round(float(roc_auc_score(y_prog, oof_probs)), 4),
                        "pr_auc": round(float(average_precision_score(y_prog, oof_probs)), 4),
                        "f1": round(float(f1_score(y_prog, preds, zero_division=0)), 4),
                        "balanced_accuracy": round(float(balanced_accuracy_score(y_prog, preds)), 4),
                        "brier_score": round(float(brier_score_loss(y_prog, oof_probs)), 4),
                    }
                    state["classification_results"][model_name] = metrics
                    self._log(run_id, state, f"[Classifier] {model_name}: ROC-AUC={metrics['roc_auc']}, PR-AUC={metrics['pr_auc']}, Brier={metrics['brier_score']}")

            for model_name, scale_num in surv_specs:
                state["current_stage"] = "Training Survival & Risk Models (PROGRESSDAY)"
                state["current_model"] = model_name
                oof_risk = np.zeros(len(df), dtype=float)
                oof_days = np.zeros(len(df), dtype=float)
                prev_surv = self._load_latest_checkpoint(run_id, state, f"oof_surv_{model_name}")
                if prev_surv is not None:
                    oof_risk, oof_days = prev_surv["oof_risk"], prev_surv["oof_days"]

                for fold_idx, (tr_idx, va_idx) in enumerate(splits):
                    step_key = f"fold_surv_{model_name}_f{fold_idx}"
                    if step_key in state["completed_steps"]:
                        continue
                    if self._check_control(run_id, state, ctrl) != "CONTINUE":
                        return

                    state["current_fold"] = f"{fold_idx + 1}/{n_splits}"
                    self._save_state(run_id, state)

                    X_tr, X_va = X.iloc[tr_idx], X.iloc[va_idx]
                    pre = self._build_preprocessor(X_tr, scale_numeric=scale_num)
                    X_tr_p = pre.fit_transform(X_tr)
                    X_va_p = pre.transform(X_va)

                    if model_name == "CoxPH_Ridge":
                        est = RidgeCoxPH(alpha=0.25).fit(X_tr_p, y_days[tr_idx], y_prog[tr_idx])
                    elif model_name == "RandomSurvivalForest":
                        est = RandomSurvivalForestWrapper(random_state=42).fit(X_tr_p, y_days[tr_idx], y_prog[tr_idx])
                    else:
                        est = SurvivalGradientRiskProxy(use_xgb=HAS_XGB, random_state=42).fit(X_tr_p, y_days[tr_idx], y_prog[tr_idx])

                    oof_risk[va_idx] = est.predict_risk(X_va_p)
                    oof_days[va_idx] = est.predict_expected_days(X_va_p)
                    done_units += 1
                    state["progress_pct"] = round(min(95.0, (done_units / total_units) * 100.0), 1)
                    self._save_checkpoint(run_id, state, f"oof_surv_{model_name}_f{fold_idx}", {"oof_risk": oof_risk, "oof_days": oof_days})
                    self._save_checkpoint(run_id, state, step_key, {"done": True})

                if model_name not in state["survival_results"]:
                    c_idx = harrell_c_index(y_days, oof_risk, y_prog)
                    event_mask = y_prog == 1
                    mae_events = mean_absolute_error(y_days[event_mask], oof_days[event_mask])
                    q33, q66 = np.quantile(oof_risk, [0.333, 0.667])
                    low_rate = float(y_prog[oof_risk <= q33].mean())
                    high_rate = float(y_prog[oof_risk >= q66].mean())
                    metrics = {
                        "model": model_name,
                        "c_index": round(float(c_idx), 4),
                        "event_day_mae": round(float(mae_events), 2),
                        "low_risk_tertile_prog_rate": round(low_rate, 4),
                        "high_risk_tertile_prog_rate": round(high_rate, 4),
                    }
                    state["survival_results"][model_name] = metrics
                    self._log(run_id, state, f"[Survival] {model_name}: C-index={metrics['c_index']}, Event-Day MAE={metrics['event_day_mae']}")

            if self._check_control(run_id, state, ctrl) != "CONTINUE":
                return

            state["current_stage"] = "Finalizing Best Models & Generating Report"
            state["current_model"] = None
            state["current_fold"] = None
            self._save_state(run_id, state)

            best_clf = max(
                state["classification_results"].values(),
                key=lambda m: (m["roc_auc"], -m["brier_score"], m["pr_auc"]),
            )
            best_surv = max(
                state["survival_results"].values(),
                key=lambda m: (m["c_index"], -m["event_day_mae"]),
            )

            clf_pre = self._build_preprocessor(X, scale_numeric=(best_clf["model"] == "LogisticRegression_L2"))
            X_clf_all = clf_pre.fit_transform(X)
            if best_clf["model"] == "LogisticRegression_L2":
                final_clf = LogisticRegression(max_iter=1000, class_weight=self._balanced_dict(y_prog), random_state=42).fit(X_clf_all, y_prog)
            elif best_clf["model"] == "RandomForest_Incremental":
                final_clf = RandomForestClassifier(n_estimators=200, max_depth=8, class_weight=self._balanced_dict(y_prog), random_state=42, n_jobs=-1).fit(X_clf_all, y_prog)
            elif HAS_XGB:
                pos_w = max((y_prog == 0).sum() / max((y_prog == 1).sum(), 1), 1.0)
                final_clf = xgb.XGBClassifier(n_estimators=150, max_depth=4, learning_rate=0.05, scale_pos_weight=pos_w, eval_metric="logloss", random_state=42).fit(X_clf_all, y_prog)
            else:
                final_clf = HistGradientBoostingClassifier(max_iter=120, learning_rate=0.06, max_depth=5, random_state=42).fit(X_clf_all, y_prog)

            surv_pre = self._build_preprocessor(X, scale_numeric=(best_surv["model"] != "RandomSurvivalForest"))
            X_surv_all = surv_pre.fit_transform(X)
            if best_surv["model"] == "CoxPH_Ridge":
                final_surv = RidgeCoxPH(alpha=0.25).fit(X_surv_all, y_days, y_prog)
            elif best_surv["model"] == "RandomSurvivalForest":
                final_surv = RandomSurvivalForestWrapper(random_state=42).fit(X_surv_all, y_days, y_prog)
            else:
                final_surv = SurvivalGradientRiskProxy(use_xgb=HAS_XGB, random_state=42).fit(X_surv_all, y_days, y_prog)

            bundle_path = os.path.join(self._run_dir(run_id), "models", f"novartis_best_model_bundle_{run_id}.joblib")
            atomic_joblib_dump({
                "run_id": run_id,
                "dataset_id": state["dataset_id"],
                "features": kept_cols,
                "best_classifier": {"preprocessor": clf_pre, "model": final_clf, "metrics": best_clf},
                "best_survival": {"preprocessor": surv_pre, "model": final_surv, "metrics": best_surv},
            }, bundle_path)

            state["best_models"] = {
                "best_classifier": best_clf,
                "best_survival": best_surv,
                "bundle_path": bundle_path,
            }

            report_json_path = os.path.join(self._run_dir(run_id), "reports", f"training_report_{run_id}.json")
            report_pdf_path = os.path.join(self._run_dir(run_id), "reports", f"training_report_{run_id}.pdf")
            atomic_write_json(report_json_path, {
                "project": "Novartis Breast Cancer Progression Prediction",
                "run_id": run_id,
                "dataset_id": state["dataset_id"],
                "generated_at": utc_now_iso(),
                "dataset_summary": val,
                "classification_leaderboard": sorted(state["classification_results"].values(), key=lambda x: x["roc_auc"], reverse=True),
                "survival_leaderboard": sorted(state["survival_results"].values(), key=lambda x: x["c_index"], reverse=True),
                "best_models": state["best_models"],
            })
            self._generate_pdf_report(report_pdf_path, state)

            state["report_paths"] = {"json": report_json_path, "pdf": report_pdf_path}
            state["progress_pct"] = 100.0
            state["status"] = "COMPLETED"
            state["current_stage"] = "Completed"
            self._log(run_id, state, f"Completed! Best Classifier: {best_clf['model']} (AUC={best_clf['roc_auc']}), Best Survival: {best_surv['model']} (C-index={best_surv['c_index']}).")
        except Exception as exc:
            state["status"] = "FAILED"
            state["error"] = str(exc)
            self._log(run_id, state, f"ERROR: {exc}")

    def _generate_pdf_report(self, pdf_path: str, state: dict) -> None:
        doc = SimpleDocTemplate(pdf_path, pagesize=letter)
        styles = getSampleStyleSheet()
        elems = [
            Paragraph("Novartis Breast Cancer Progression Prediction — Training Report", styles["Title"]),
            Spacer(1, 8),
            Paragraph(f"Run ID: {state['run_id']} | Dataset ID: {state['dataset_id']}", styles["Normal"]),
            Paragraph(f"Generated: {utc_now_iso()}", styles["Normal"]),
            Spacer(1, 12),
            Paragraph("1. Dataset Summary", styles["Heading2"]),
            Paragraph(
                f"Valid Patients: {state['validation']['valid_rows']} | "
                f"Progressed (PROGRESS=1): {state['validation']['progress_positive_count']} "
                f"({state['validation']['progress_rate']*100:.1f}%) | "
                f"Median Time: {state['validation']['progressday_median']:.1f} days",
                styles["Normal"],
            ),
            Spacer(1, 12),
            Paragraph("2. Progression Classification Models (PROGRESS)", styles["Heading2"]),
        ]
        clf_rows = [["Model", "ROC-AUC", "PR-AUC", "F1", "Bal Acc", "Brier"]]
        for m in sorted(state["classification_results"].values(), key=lambda x: x["roc_auc"], reverse=True):
            clf_rows.append([m["model"], m["roc_auc"], m["pr_auc"], m["f1"], m["balanced_accuracy"], m["brier_score"]])
        t1 = Table(clf_rows)
        t1.setStyle(TableStyle([
            ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#0460A9")),
            ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
            ("GRID", (0, 0), (-1, -1), 0.5, colors.grey),
        ]))
        elems.extend([t1, Spacer(1, 12), Paragraph("3. Survival & Progression Risk Models (PROGRESSDAY + PROGRESS)", styles["Heading2"])])

        surv_rows = [["Model", "Harrell C-index", "Event-Day MAE", "Low-Risk Rate", "High-Risk Rate"]]
        for m in sorted(state["survival_results"].values(), key=lambda x: x["c_index"], reverse=True):
            surv_rows.append([m["model"], m["c_index"], m["event_day_mae"], m["low_risk_tertile_prog_rate"], m["high_risk_tertile_prog_rate"]])
        t2 = Table(surv_rows)
        t2.setStyle(TableStyle([
            ("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#E74A21")),
            ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
            ("GRID", (0, 0), (-1, -1), 0.5, colors.grey),
        ]))
        elems.extend([
            t2,
            Spacer(1, 12),
            Paragraph("4. Best Selected Models", styles["Heading2"]),
            Paragraph(f"Best Progression Classifier: {state['best_models']['best_classifier']['model']} (ROC-AUC={state['best_models']['best_classifier']['roc_auc']})", styles["Normal"]),
            Paragraph(f"Best Survival & Risk Model: {state['best_models']['best_survival']['model']} (C-index={state['best_models']['best_survival']['c_index']})", styles["Normal"]),
        ])
        doc.build(elems)
