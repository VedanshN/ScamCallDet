# Deployment & Operations

> **Note:** The Dockerfiles (`server/Dockerfile`, `server/Dockerfile.gpu`) and `server/docker-compose.yml` in this repo currently target the earlier `server.main:app` `/v1/stream` layout (`config.py`, `asr.py`, `pipeline.py`). To containerize the active `server/main.py`, add `torch`, `transformers`, `pandas`, and `ollama` to `server/requirements.txt`, include `scam_detection.pth` in the image, run `uvicorn main:app` with `WORKDIR /app/server`, and point to a running Ollama host with `gemma3:1b` pulled.

## Containerization (Example `Dockerfile`)

### CPU image
```dockerfile
FROM python:3.11-slim

WORKDIR /app
COPY server/requirements.txt ./server/requirements.txt
RUN pip install --no-cache-dir -r server/requirements.txt

COPY server ./server

ENV WHISPER_MODEL=base.en \
    WHISPER_DEVICE=cpu \
    WHISPER_COMPUTE_TYPE=int8

EXPOSE 8000
CMD ["uvicorn", "server.main:app", "--host", "0.0.0.0", "--port", "8000"]
```

For **GPU deployment**, use an NVIDIA CUDA base image (`nvidia/cuda:12.x-cudnn-runtime-ubuntu22.04`) matching the `ctranslate2` wheel requirements and set `WHISPER_DEVICE=cuda` and `WHISPER_COMPUTE_TYPE=float16` (or `int8_float16`).

## TLS Termination (`wss://`)

The Android app enforces `android:usesCleartextTraffic="false"`, so production traffic **must** use `wss://` behind a TLS reverse proxy.

### Example `nginx` WebSocket Block
```nginx
location /v1/stream {
    proxy_pass http://127.0.0.1:8000;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header Authorization $http_authorization;
    proxy_read_timeout 3600s;
    proxy_send_timeout 60s;
}
```

### Example `Caddyfile`
```caddyfile
api.example.com {
    reverse_proxy /v1/stream 127.0.0.1:8000
    reverse_proxy /healthz 127.0.0.1:8000
}
```

## Scaling & Concurrency
- **One `WhisperModel` per worker process**: Loading multiple workers on a single GPU multiplies VRAM usage. Prefer `uvicorn --workers 1` per GPU container and scale horizontally across replicas/GPUs behind a load balancer.
- **Sticky sessions not required**: Each WebSocket stays pinned to one backend instance for the duration of the call, and audio buffers are ephemeral in memory.
- **Warmup on startup**: Consider hitting an internal startup hook or short dummy audio buffer so the first caller doesn't pay the model load latency.

## Operational Checklist
- Pin `faster-whisper`, `ctranslate2`, and CUDA/cuDNN versions before promoting to production.
- Monitor:
  - `active_calls` and `total_alerts` from `/metrics`
  - ASR real-time factor (target **RTF < 0.5** per stream)
  - GPU VRAM / CPU utilization and memory growth (watch for leaked sessions)
  - WebSocket disconnect / close-code rates (`1008`, `1009`)
- Use `GET /healthz` for container readiness/liveness probes (note: do **not** put `/metrics` on the public internet without auth/network restriction).
