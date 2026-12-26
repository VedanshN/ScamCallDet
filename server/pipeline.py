"""Transcript aggregation, scam detection interface, and alert hysteresis."""

from __future__ import annotations

import re
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import List


@dataclass
class DetectionResult:
    risk_score: float
    label: str
    indicators: List[str] = field(default_factory=list)
    model_version: str = "baseline-0.1.0"


class TranscriptAggregator:
    """Deduplicates overlapping text between consecutive faster-whisper windows."""

    def __init__(self, max_chars: int = 2000) -> None:
        self._max_chars = max(100, max_chars)
        self._full_text = ""

    @property
    def text(self) -> str:
        return self._full_text

    def append(self, chunk_text: str) -> str:
        cleaned = " ".join(chunk_text.strip().split())
        if not cleaned:
            return ""

        if not self._full_text:
            self._full_text = cleaned
            return cleaned

        existing_words = self._full_text.split()
        new_words = cleaned.split()

        max_overlap = min(len(existing_words), len(new_words), 20)
        overlap_len = 0
        for k in range(max_overlap, 0, -1):
            tail = [w.lower().strip(".,!?") for w in existing_words[-k:]]
            head = [w.lower().strip(".,!?") for w in new_words[:k]]
            if tail == head:
                overlap_len = k
                break

        delta_words = new_words[overlap_len:]
        if not delta_words:
            return ""

        delta = " ".join(delta_words)
        self._full_text = f"{self._full_text} {delta}"
        if len(self._full_text) > self._max_chars:
            self._full_text = self._full_text[-self._max_chars :]
        return delta


class ScamDetector(ABC):
    """Pluggable interface for the custom trained scam detection model."""

    @abstractmethod
    def predict(self, rolling_transcript: str) -> DetectionResult:
        raise NotImplementedError


class KeywordBaselineDetector(ScamDetector):
    """Placeholder baseline detector until the custom trained model is plugged in."""

    _RULES = (
        (r"\bgift card(s)?\b", 0.35, "gift_card"),
        (r"\bwire transfer\b", 0.35, "wire_transfer"),
        (r"\bcrypto(currency)?|bitcoin\b", 0.30, "crypto_payment"),
        (r"\bone[- ]time (password|code)|otp\b", 0.40, "otp_request"),
        (r"\bsocial security\b|\bssn\b", 0.35, "ssn_request"),
        (r"\baccount (will be )?(suspended|blocked|locked)\b", 0.30, "account_threat"),
        (r"\bact now|urgent(ly)?|immediately\b", 0.20, "urgency"),
        (r"\bremote access|anydesk|teamviewer\b", 0.40, "remote_access"),
    )

    def __init__(self, model_version: str = "baseline-0.1.0") -> None:
        self._model_version = model_version

    def predict(self, rolling_transcript: str) -> DetectionResult:
        lower = rolling_transcript.lower()
        score = 0.0
        indicators: List[str] = []

        for pattern, weight, tag in self._RULES:
            if re.search(pattern, lower):
                score += weight
                indicators.append(tag)

        score = min(1.0, round(score, 4))
        if score >= 0.7:
            label = "high_risk"
        elif score >= 0.35:
            label = "suspicious"
        else:
            label = "benign"

        return DetectionResult(
            risk_score=score,
            label=label,
            indicators=indicators,
            model_version=self._model_version,
        )


class AlertHysteresis:
    """Requires repeated high-risk windows before emitting an alert event."""

    def __init__(self, threshold: float = 0.70, required_windows: int = 2) -> None:
        self._threshold = threshold
        self._required = max(1, required_windows)
        self._streak = 0

    def should_alert(self, risk_score: float) -> bool:
        if risk_score >= self._threshold:
            self._streak += 1
        else:
            self._streak = 0
        return self._streak >= self._required
