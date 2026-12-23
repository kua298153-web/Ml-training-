# Google Colab / Kaggle One-Cell Backend Launcher
# Upload novartis_ml_engine.py and server.py into the same folder, then run:
#
# !pip -q install fastapi uvicorn python-multipart xgboost scikit-learn pandas numpy scipy reportlab joblib
# !pip -q install scikit-survival || true

import os
import re
import time
import secrets
import subprocess

if os.path.exists("/content"):
    from google.colab import drive
    drive.mount("/content/drive")
    WORKSPACE = "/content/drive/MyDrive/novartis_ml_workspace"
else:
    WORKSPACE = "/kaggle/working/novartis_ml_workspace"

os.makedirs(WORKSPACE, exist_ok=True)
TOKEN = secrets.token_urlsafe(12)
os.environ["NOVARTIS_WORKSPACE"] = WORKSPACE
os.environ["NOVARTIS_API_TOKEN"] = TOKEN

uvicorn_proc = subprocess.Popen(["uvicorn", "server:app", "--host", "0.0.0.0", "--port", "8000"])

subprocess.run(
    "wget -q -O cloudflared https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 && chmod +x cloudflared",
    shell=True,
    check=True,
)
cf_proc = subprocess.Popen(
    ["./cloudflared", "tunnel", "--url", "http://localhost:8000"],
    stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT,
    text=True,
)

public_url = None
for _ in range(30):
    line = cf_proc.stdout.readline()
    m = re.search(r"https://[a-zA-Z0-9-]+\.trycloudflare\.com", line)
    if m:
        public_url = m.group(0)
        break
    time.sleep(0.5)

print("============================================")
print("NOVARTIS ML TRAINING MANAGER BACKEND READY")
print("Server URL :", public_url)
print("API Token  :", TOKEN)
print("Workspace  :", WORKSPACE)
print("============================================")
