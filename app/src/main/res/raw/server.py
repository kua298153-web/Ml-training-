import os
import secrets
from fastapi import FastAPI, UploadFile, File, Depends, HTTPException, Header
from fastapi.responses import FileResponse
from pydantic import BaseModel

from novartis_ml_engine import (
    NovartisDatasetManager,
    NovartisTrainingEngine,
    HAS_XGB,
    HAS_SKSURV,
    validate_safe_id,
)

WORKSPACE_DIR = os.environ.get("NOVARTIS_WORKSPACE", "./novartis_workspace")
API_TOKEN = os.environ.get("NOVARTIS_API_TOKEN") or secrets.token_urlsafe(16)
MAX_UPLOAD_BYTES = 250 * 1024 * 1024  # 250 MB

app = FastAPI(title="Novartis ML Training Manager API")
dataset_mgr = NovartisDatasetManager(WORKSPACE_DIR)
engine = NovartisTrainingEngine(WORKSPACE_DIR)


def verify_token(authorization: str = Header(default="")):
    expected = f"Bearer {API_TOKEN}"
    if not secrets.compare_digest(authorization, expected):
        raise HTTPException(status_code=401, detail="Invalid or missing API token.")


class CreateRunRequest(BaseModel):
    dataset_id: str
    n_splits: int = 5
    random_state: int = 42


@app.get("/health")
def health():
    return {
        "status": "ok",
        "project": "Novartis Breast Cancer Progression Prediction",
        "has_xgboost": HAS_XGB,
        "has_sksurv": HAS_SKSURV,
        "workspace_dir": os.path.abspath(WORKSPACE_DIR),
    }


@app.post("/datasets/upload", dependencies=[Depends(verify_token)])
async def upload_dataset(file: UploadFile = File(...)):
    raw = await file.read()
    if len(raw) > MAX_UPLOAD_BYTES:
        raise HTTPException(status_code=413, detail="Uploaded file exceeds 250 MB limit.")
    try:
        return dataset_mgr.ingest_upload(file.filename or "dataset.csv", raw)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/datasets", dependencies=[Depends(verify_token)])
def list_datasets():
    return dataset_mgr.list_datasets()


@app.post("/runs", dependencies=[Depends(verify_token)])
def create_run(req: CreateRunRequest):
    try:
        validate_safe_id(req.dataset_id, "dataset_id")
        manifest = dataset_mgr.get_dataset(req.dataset_id)
        run_id = engine.create_run(manifest, n_splits=req.n_splits, random_state=req.random_state)
        return engine.start_run(run_id)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/runs", dependencies=[Depends(verify_token)])
def list_runs():
    return engine.list_runs()


@app.get("/runs/{run_id}", dependencies=[Depends(verify_token)])
def get_run(run_id: str):
    try:
        validate_safe_id(run_id, "run_id")
        return engine.get_status(run_id)
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="Run not found.")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/start", dependencies=[Depends(verify_token)])
def start_run(run_id: str):
    try:
        return engine.start_run(run_id)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/pause", dependencies=[Depends(verify_token)])
def pause_run(run_id: str):
    try:
        return engine.pause_run(run_id)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/resume", dependencies=[Depends(verify_token)])
def resume_run(run_id: str):
    try:
        return engine.resume_run(run_id)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.post("/runs/{run_id}/stop", dependencies=[Depends(verify_token)])
def stop_run(run_id: str):
    try:
        return engine.stop_run(run_id)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@app.get("/runs/{run_id}/download/model", dependencies=[Depends(verify_token)])
def download_model(run_id: str):
    st = engine.get_status(run_id)
    path = st.get("best_models", {}).get("bundle_path")
    if not path or not os.path.exists(path):
        raise HTTPException(status_code=404, detail="Trained model bundle not available yet.")
    return FileResponse(path, filename=os.path.basename(path), media_type="application/octet-stream")


@app.get("/runs/{run_id}/download/report", dependencies=[Depends(verify_token)])
def download_report(run_id: str, fmt: str = "pdf"):
    st = engine.get_status(run_id)
    if fmt.lower() not in ("pdf", "json"):
        raise HTTPException(status_code=400, detail="Format must be pdf or json.")
    path = st.get("report_paths", {}).get(fmt.lower())
    if not path or not os.path.exists(path):
        raise HTTPException(status_code=404, detail="Training report not available yet.")
    media = "application/pdf" if fmt.lower() == "pdf" else "application/json"
    return FileResponse(path, filename=os.path.basename(path), media_type=media)
