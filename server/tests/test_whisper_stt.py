"""Unit tests for server/whisper_stt.py using a stubbed faster-whisper model."""

import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from server.whisper_stt import StreamingWhisperSession, transcribe_pcm16


class _FakeWhisperModel:
    def __init__(self, responses):
        self._responses = list(responses)
        self.calls = 0

    def transcribe(self, audio, language=None, vad_filter=True, beam_size=1, best_of=1, condition_on_previous_text=False):
        text = self._responses[self.calls] if self.calls < len(self._responses) else ""
        self.calls += 1
        return [SimpleNamespace(text=text)], SimpleNamespace(language=language)


class TestWhisperStt(unittest.TestCase):
    def test_odd_byte_pcm_alignment(self):
        fake = _FakeWhisperModel(["hello world"])
        # 5 bytes -> safely trims to 4 bytes (2 int16 samples)
        result = transcribe_pcm16(b"\x00\x01\x02\x03\xff", model=fake)
        self.assertEqual(result, "hello world")

    def test_streaming_session_sliding_window_and_flush(self):
        fake = _FakeWhisperModel([
            "please buy a gift card",
            "gift card and read the otp",
            "right now",
        ])
        session = StreamingWhisperSession(
            sample_rate=10,
            window_seconds=1.0,   # 20 bytes per window
            overlap_seconds=0.5,  # 10 bytes step
            model=fake,
        )
        # First 20 bytes triggers window 1.
        d1 = session.push_pcm(b"\x00\x00" * 10)
        self.assertEqual(d1, ["please buy a gift card"])

        # Next 10 bytes triggers window 2 (overlap deduplicated).
        d2 = session.push_pcm(b"\x00\x00" * 5)
        self.assertEqual(d2, ["and read the otp"])

        # Flush transcribes remaining 10 bytes.
        flushed = session.flush()
        self.assertEqual(flushed, "right now")
        self.assertEqual(session.full_text, "please buy a gift card and read the otp right now")
        session.clear()
        self.assertIsNone(session.flush())


if __name__ == "__main__":
    unittest.main()
