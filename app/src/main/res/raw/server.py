"""Hardened FastAPI Backend for Novartis ML Training Manager.

Security & Reliability Upgrades:
- Minimal unauthenticated `/health`; detailed capabilities behind auth on `/status`
- Bounded chunked streaming upload to temp file with live SHA-256 & 250 MiB limit
- Strict cleanup of temp files in `try/finally`
- Constant-time Bearer token check + minimum token strength enforcement + auth backoff
- Strict workspace path confinement on every download & sanitized error responses
- Security headers middleware (`nosniff`, `no-store`, `DENY`, `no-referrer`)
- No wildcard CORS origins on authenticated endpoints
- Single active training run guard to prevent resource exhaustion
"""

import hashlib
import os
import secrets
import tempfile
import threading
import time
from collections import defaultdict
from typing import Dict, List

from fastapi import Depends, FastAPI, File, Header, HTTPException, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, Field

from novartis_ml_engine import (
    COPY_CHUNK_BYTES,
    HAS_ML_DEPS,
    HAS_SKSURV,
    HAS_XGB,
    NovartisDatasetManager,
    NovartisTrainingEngine,
    validate_safe_id,
    verify_path_confined,
)

WORKSPACE_DIR = os.environ.get("NOVARTIS_WORKSPACE", "./novartis_workspace")
_env_token = os.environ.get("NOVARTIS_API_TOKEN", "").strip()
if _env_token and len(_env_token) < 20:
    raise RuntimeError("NOVARTIS_API_TOKEN must be at least 20 characters long.")
API_TOKEN = _env_token or secrets.token_urlsafe(32)
MAX_UPLOAD_BYTES = int(os.environ.get("NOVARTIS_MAX_UPLOAD_BYTES", str(250 * 1024 * 1024)))
MAX_UPLOAD_MB = max(1, MAX_UPLOAD_BYTES // (1024 * 1024))

ALLOWED_ORIGINS = [
    o.strip() for o in os.environ.get("NOVARTIS_ALLOWED_ORIGINS", "").split(",") if o.strip()
]

# Simple in-memory brute-force backoff per client IP
_AUTH_FAIL_LOCK = threading.Lock()
_AUTH_FAILS: Dict[str, List[float]] = defaultdict(list)
AUTH_WINDOW_SECONDS = 60.0
AUTH_MAX_FAILS = 10

app = FastAPI(
    title="Novartis ML Training Manager API",
    docs_url=None,
    redoc_url=None,
    openapi_url=None,
)

if ALLOWED_ORIGINS:
    app.add_middleware(
        CORSMiddleware,
        allow_origins=ALLOWED_ORIGINS,
        allow_credentials=False,
        allow_methods=["GET", "POST"],
        allow_headers=["Authorization", "Content-Type"],
    )


@app.middleware("http")
async def security_headers_middleware(request: Request, call_next):
    response = await call_next(request)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["Cache-Control"] = "no-store"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["X-Frame-Options"] = "DENY"
    return response


dataset_mgr = NovartisDatasetManager(WORKSPACE_DIR)
engine = NovartisTrainingEngine(WORKSPACE_DIR)


def _client_key(request: Request) -> str:
    return request.client.host if request.client else "unknown"


def _check_rate_limit(client_ip: str) -> None:
    now = time.monotonic()
    with _AUTH_FAIL_LOCK:
        recent = [t for t in _AUTH_FAILS[client_ip] if now - t < AUTH_WINDOW_SECONDS]
        _AUTH_FAILS[client_ip] = recent
        if len(recent) >= AUTH_MAX_FAILS:
            raise HTTPException(
                status_code=429,
                detail="Too many failed authentication attempts. Wait 60 seconds.",
            )


def _record_auth_failure(client_ip: str) -> None:
    now = time.monotonic()
    with _AUTH_FAIL_LOCK:
        _AUTH_FAILS[client_ip].append(now)


def _clear_auth_failures(client_ip: str) -> None:
    with _AUTH_FAIL_LOCK:
        _AUTH_FAILS.pop(client_ip, None)


def verify_token(request: Request, authorization: str = Header(default="")):
    client_ip = _client_key(request)
    _check_rate_limit(client_ip)
    expected = f"Bearer {API_TOKEN}"
    if not authorization or not secrets.compare_digest(authorization, expected):
        _record_auth_failure(client_ip)
        raise HTTPException(status_code=401, detail="Invalid or missing API token.")
    _clear_auth_failures(client_ip)


class CreateRunRequest(BaseModel):
    dataset_id: str
    n_splits: int = Field(default=5, ge=2, le=10)
    random_state: int = Field(default=42, ge=0, le=2_147_483_647)


@app.get("/health")
def health():
    """Minimal unauthenticated liveness probe (no internal paths or library versions)."""
    return {"status": "ok"}


@app.get("/status", dependencies=[Depends(verify_token)])
def authenticated_status():
    """Authenticated backend capability summary (omits raw host filesystem paths)."""
    return {
        "status": "ok",
        "project": "Novartis Breast Cancer Progression Prediction",
        "has_ml_deps": HAS_ML_DEPS,
        "has_xgboost": HAS_XGB,
        "has_sksurv": HAS_SKSURV,
        "max_upload_mb": MAX_UPLOAD_MB,
        "has_active_run": engine.has_active_run(),
        "workspace_dir": "private-workspace",
    }


def _sanitize_upload_extension(filename: str) -> str:
    safe_name = os.path.basename((filename or "").replace("\\", "/"))
    ext = os.path.splitext(safe_name)[1].lower()
    if ext not in (".csv", ".zip"):
        raise HTTPException(
            status_code=400,
            detail="Unsupported file type. Only .csv and .zip archives are accepted.",
        )
    return ext


@app.post("/datasets/upload", dependencies=[Depends(verify_token)])
async def upload_dataset(file: UploadFile = File(...)):
    safe_name = os.path.basename((file.filename or "dataset.csv").replace("\\", "/"))
    ext = _sanitize_upload_extension(safe_name)

    fd, tmp_path = tempfile.mkstemp(prefix="novartis_upload_", suffix=ext)
    os.close(fd)
    hasher = hashlib.sha256()
    total_bytes = 0
    try:
        with open(tmp_path, "wb") as out:
            while True:
                chunk = await file.read(COPY_CHUNK_BYTES)
                if not chunk:
                    break
                total_bytes += len(chunk)
                if total_bytes > MAX_UPLOAD_BYTES:
                    raise HTTPException(
                        status_code=413,
                        detail=f"Uploaded file exceeds {MAX_UPLOAD_MB} MB limit.",
                    )
                hasher.update(chunk)
                out.write(chunk)

        if total_bytes == 0:
            raise HTTPException(status_code=400, detail="Uploaded file is empty.")

        return dataset_mgr.ingest_upload_file(
            safe_name, tmp_path, file_sha256=hasher.hexdigest()
        )
    except HTTPException:
        raise
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except Exception:
        raise HTTPException(status_code=400, detail="Dataset upload or validation failed.")
    finally:
        await file.close()
        if os.path.exists(tmp_path):
            try:
                os.remove(tmp_path)
            except OSError:
                pass


@app.get("/datasets", dependencies=[Depends(verify_token)])
def list_datasets():
    items = dataset_mgr.list_datasets()
    # Strip raw server-side filesystem paths from API response
    return [_redact_manifest(m) for m in items]


def _redact_manifest(manifest: dict) -> dict:
    clean = {k: v for k, v in manifest.items() if k != "csv_path"}
    val = manifest.get("validation")
    if isinstance(val, dict):
        clean["validation"] = {k: v for k, v in val.items() if k != "cleaned_csv_path"}
    return clean


def _redact_run_state(state: dict) -> dict:
    clean = {
        k: v for k, v in state.items()
        if k not in ("cleaned_csv_path", "report_paths")
    }
    best = state.get("best_models")
    if isinstance(best, dict):
        clean["best_models"] = {k: v for k, v in best.items() if k != "bundle_path"}
    val = state.get("validation")
    if isinstance(val, dict):
        clean["validation"] = {k: v for k, v in val.items() if k != "cleaned_csv_path"}
    return clean


@app.post("/runs", dependencies=[Depends(verify_token)])
def create_run(req: CreateRunRequest):
    try:
        validate_safe_id(req.dataset_id, "dataset_id")
        if engine.has_active_run():
            raise HTTPException(
                status_code=409,
                detail="Another training run is already active. Pause or stop it first.",
            )
        manifest = dataset_mgr.get_dataset(req.dataset_id)
        run_id = engine.create_run(
            manifest, n_splits=req.n_splits, random_state=req.random_state
        )
        return _redact_run_state(engine.start_run(run_id))
    except HTTPException:
        raise
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Dataset not found.")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc))


@app.get("/runs", dependencies=[Depends(verify_token)])
def list_runs():
    return [_redact_run_state(r) for r in engine.list_runs()]


@app.get("/runs/{run_id}", dependencies=[Depends(verify_token)])
def get_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return _redact_run_state(engine.get_status(run_id))
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/start", dependencies=[Depends(verify_token)])
def start_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return _redact_run_state(engine.start_run(run_id))
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/pause", dependencies=[Depends(verify_token)])
def pause_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return _redact_run_state(engine.pause_run(run_id))
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/resume", dependencies=[Depends(verify_token)])
def resume_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return _redact_run_state(engine.resume_run(run_id))
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/stop", dependencies=[Depends(verify_token)])
def stop_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return _redact_run_state(engine.stop_run(run_id))
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/runs/{run_id}/download/model", dependencies=[Depends(verify_token)])
def download_model(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        st = engine.get_status(run_id)
        path = st.get("best_models", {}).get("bundle_path")
        if not path:
            raise HTTPException(status_code=404, detail="Trained model bundle not available yet.")
        confined = verify_path_confined(os.path.join(WORKSPACE_DIR, "runs", run_id, "models"), path)
        if not os.path.exists(confined):
            raise HTTPException(status_code=404, detail="Trained model bundle not found.")
        return FileResponse(
            confined,
            filename=os.path.basename(confined),
            media_type="application/octet-stream",
        )
    except HTTPException:
        raise
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError:
        raise HTTPException(status_code=400, detail="Invalid model download request.")


@app.get("/runs/{run_id}/download/report", dependencies=[Depends(verify_token)])
def download_report(run_id: str, fmt: str = "pdf"):
    try:
        validate_safe_id(run_id, "run_id")
        fmt_low = fmt.lower()
        if fmt_low not in ("pdf", "json"):
            raise HTTPException(status_code=400, detail="Format must be pdf or json.")
        st = engine.get_status(run_id)
        path = st.get("report_paths", {}).get(fmt_low)
        if not path:
            raise HTTPException(status_code=404, detail="Training report not available yet.")
        confined = verify_path_confined(os.path.join(WORKSPACE_DIR, "runs", run_id, "reports"), path)
        if not os.path.exists(confined):
            raise HTTPException(status_code=404, detail="Training report not found.")
        media = "application/pdf" if fmt_low == "pdf" else "application/json"
        return FileResponse(confined, filename=os.path.basename(confined), media_type=media)
    except HTTPException:
        raise
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError:
        raise HTTPException(status_code=400, detail="Invalid report download request.")
