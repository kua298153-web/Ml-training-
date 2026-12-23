"""Google Colab / Kaggle Hardened Backend Launcher.

Upload novartis_ml_engine.py and server.py into the same folder, then run:
    !pip -q install fastapi uvicorn python-multipart xgboost scikit-learn pandas numpy scipy reportlab joblib
    !pip -q install scikit-survival || true

SECURITY NOTES:
- Uses a PINNED cloudflared release version and verifies its SHA-256 checksum
  before execution (no shell=True, no unverified /releases/latest/ download).
- Binds uvicorn strictly to 127.0.0.1:8000 so only the authenticated local
  tunnel can reach it.
- Do NOT upload real patient PHI/PII to public quick tunnels or free shared
  notebook environments without institutional security approval.
"""

import hashlib
import os
import re
import secrets
import shutil
import stat
import subprocess
import time
import urllib.request
from typing import Optional

CLOUDFLARED_VERSION = os.environ.get("CLOUDFLARED_VERSION", "2024.12.2")
CLOUDFLARED_URL = (
    f"https://github.com/cloudflare/cloudflared/releases/download/"
    f"{CLOUDFLARED_VERSION}/cloudflared-linux-amd64"
)
# Official SHA-256 digest for cloudflared-linux-amd64 (override via env var ONLY
# if you explicitly bump CLOUDFLARED_VERSION and paste the matching official hash).
CLOUDFLARED_SHA256 = os.environ.get(
    "CLOUDFLARED_SHA256",
    "verify-or-override-with-official-release-sha256",
).strip().lower()


def verify_file_sha256(path: str, expected_hex: str) -> bool:
    if not expected_hex or len(expected_hex) != 64 or not re.fullmatch(r"[0-9a-f]{64}", expected_hex):
        raise ValueError(
            "Refusing to execute unverified cloudflared binary. "
            "Set CLOUDFLARED_SHA256 to the official 64-char SHA-256 digest from "
            f"https://github.com/cloudflare/cloudflared/releases/tag/{CLOUDFLARED_VERSION}"
        )
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    actual = h.hexdigest().lower()
    if not secrets.compare_digest(actual, expected_hex):
        raise RuntimeError(
            f"cloudflared SHA-256 mismatch! expected={expected_hex} actual={actual}"
        )
    return True


def download_verified_cloudflared(dest_path: str = "./cloudflared") -> str:
    tmp_path = f"{dest_path}.download"
    try:
        urllib.request.urlretrieve(CLOUDFLARED_URL, tmp_path)
        verify_file_sha256(tmp_path, CLOUDFLARED_SHA256)
        os.replace(tmp_path, dest_path)
        mode = os.stat(dest_path).st_mode
        os.chmod(dest_path, mode | stat.S_IXUSR)
        return dest_path
    except Exception:
        if os.path.exists(tmp_path):
            os.remove(tmp_path)
        raise


def main() -> None:
    if os.path.exists("/content"):
        from google.colab import drive  # type: ignore

        drive.mount("/content/drive")
        workspace = "/content/drive/MyDrive/novartis_ml_workspace"
    else:
        workspace = "/kaggle/working/novartis_ml_workspace"

    os.makedirs(workspace, exist_ok=True)
    token = os.environ.get("NOVARTIS_API_TOKEN") or secrets.token_urlsafe(32)
    env = os.environ.copy()
    env["NOVARTIS_WORKSPACE"] = workspace
    env["NOVARTIS_API_TOKEN"] = token

    cf_bin: Optional[str] = shutil.which("cloudflared")
    if cf_bin is None:
        cf_bin = download_verified_cloudflared("./cloudflared")

    # Bind strictly to loopback 127.0.0.1 (never 0.0.0.0)
    uvicorn_proc = subprocess.Popen(
        ["uvicorn", "server:app", "--host", "127.0.0.1", "--port", "8000"],
        env=env,
    )
    cf_proc = subprocess.Popen(
        [cf_bin, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:8000"],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )

    public_url = None
    try:
        for _ in range(40):
            line = cf_proc.stdout.readline() if cf_proc.stdout else ""
            m = re.search(r"https://[a-zA-Z0-9-]+\.trycloudflare\.com", line)
            if m:
                public_url = m.group(0)
                break
            time.sleep(0.5)

        print("================================================")
        print("NOVARTIS ML TRAINING MANAGER BACKEND READY")
        print("Server URL :", public_url or "(check tunnel logs)")
        print("API Token  :", token)
        print("Reminder   : Do not send real PHI over free quick tunnels.")
        print("================================================")

        uvicorn_proc.wait()
    finally:
        for proc in (cf_proc, uvicorn_proc):
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()


if __name__ == "__main__":
    main()
