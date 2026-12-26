# Integrating & Extending Scam Detection Models

## Active Models (Wired into `server/main.py`)

### 1. GPT-2 Scam Classifier (`server/model.py`)
- Uses `GPT2Tokenizer.from_pretrained("gpt2-medium")` and `GPT2ForSequenceClassification.from_pretrained("openai-community/gpt2", num_labels=2)`.
- Loads fine-tuned weights from `scam_detection.pth` (resolved relative to the process working directory, so start `uvicorn` from `server/`).
- Exposed via `GET /decoder_classifier?text=...`, returning `{"class": "scam"}` (label `1`) or `{"class": "normal"}` (label `0`).
- Runs on CPU (`map_location="cpu"`) in `eval()` mode with `torch.no_grad()`.

### 2. ScamGuard Investigation Agent (`server/agent.py`)
- Runs locally through Ollama (`from ollama import chat`) using model `gemma3:1b`.
- Applies the ScamGuard fraud-investigator prompt to classify risk (`LOW` / `MEDIUM` / `HIGH` / `CRITICAL`), explain manipulation tactics, ask targeted follow-up questions, and provide protective/damage-control guidance (including India cybercrime helpline `1930` / `https://cybercrime.gov.in`).
- Exposed via `POST /agent_response?text=...&call_id=...`, with per-call conversation state held in memory in `agent_responses` until cleared by `GET /endcall?call_id=...`.

---

## Reference `ScamDetector` Interface (`server/pipeline.py` — unwired)

The repo also includes a pluggable `ScamDetector` ABC and `KeywordBaselineDetector` placeholder in `server/pipeline.py` for the unified streaming pipeline spec. Replace it by subclassing `ScamDetector`:

## 1. Implement `ScamDetector`

```python
from server.pipeline import DetectionResult, ScamDetector


class CustomScamDetector(ScamDetector):
    def __init__(self, model_path: str, model_version: str = "scam-v1.0.0") -> None:
        self._model_version = model_version
        # Load your trained model once at startup (PyTorch / ONNX / scikit-learn / etc.)
        self._model = load_your_model(model_path)

    def predict(self, rolling_transcript: str) -> DetectionResult:
        # Must return a normalized risk_score in [0.0, 1.0].
        score, label, indicators = self._model.score(rolling_transcript)
        return DetectionResult(
            risk_score=float(max(0.0, min(1.0, score))),
            label=label,
            indicators=indicators,
            model_version=self._model_version,
        )
```

## 2. Wire It Into `server/main.py`

Pass your instance into `create_app(...)`:

```python
from .custom_model import CustomScamDetector

cfg = ServerConfig()
app = create_app(
    config=cfg,
    detector=CustomScamDetector(
        model_path="/models/scam_classifier.onnx",
        model_version=cfg.model_version,
    ),
)
```

## 3. Requirements & Best Practices

- **Thread safety**: `main.py` invokes `predict(...)` inside `asyncio.to_thread(...)`, so multiple calls may invoke it concurrently. Protect non-thread-safe runtimes with a lock or use a thread-safe runtime (e.g., ONNX Runtime `InferenceSession`).
- **Preload at startup**: Load weights in `__init__` (not inside `predict`) so the first live call does not stall.
- **Latency budget**: Keep `predict(...)` well under **100–200 ms** on CPU (or < 50 ms on GPU) so ASR stays the only meaningful latency contributor.
- **Score calibration**: Return probabilities/scores calibrated to `[0.0, 1.0]` so `ALERT_THRESHOLD` and the Android client's `AlertPolicy` work consistently across model versions.
- **Version tagging**: Always bump `SCAM_MODEL_VERSION` (or `model_version`) when deploying new weights so alert logs and evaluation telemetry can be traced to the exact model revision.
- **Input bounds**: `rolling_transcript` is already capped to `MAX_ROLLING_CHARS` characters, so tokenizer truncation should still be enforced safely inside your model wrapper.

## 4. Testing Your Detector

Add unit tests in `server/tests/` verifying:
1. High-risk scam scripts return `risk_score >= ALERT_THRESHOLD` and non-empty `indicators`.
2. Benign everyday calls stay well below `ALERT_THRESHOLD`.
3. Empty/short transcripts do not raise exceptions.
4. `model_version` matches the configured version string.

Run tests with:
```bash
python -m unittest discover -s server/tests -v
```
