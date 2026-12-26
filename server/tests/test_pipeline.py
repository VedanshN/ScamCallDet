"""Unit tests for server-side transcript aggregation, scam detection, and hysteresis."""

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from server.pipeline import AlertHysteresis, KeywordBaselineDetector, TranscriptAggregator


class TestTranscriptAggregator(unittest.TestCase):
    def test_overlap_deduplication(self):
        agg = TranscriptAggregator(max_chars=500)
        d1 = agg.append("Please buy a gift card")
        self.assertEqual(d1, "Please buy a gift card")

        d2 = agg.append("buy a gift card and read the code")
        self.assertEqual(d2, "and read the code")
        self.assertEqual(agg.text, "Please buy a gift card and read the code")

    def test_empty_and_duplicate_chunks(self):
        agg = TranscriptAggregator()
        self.assertEqual(agg.append("   "), "")
        self.assertEqual(agg.append("Hello world"), "Hello world")
        self.assertEqual(agg.append("hello world"), "")


class TestKeywordBaselineDetector(unittest.TestCase):
    def test_high_risk_scam_phrase(self):
        det = KeywordBaselineDetector(model_version="test-v1")
        res = det.predict("Your account will be suspended unless you send a gift card and OTP immediately")
        self.assertGreaterEqual(res.risk_score, 0.7)
        self.assertEqual(res.label, "high_risk")
        self.assertIn("gift_card", res.indicators)
        self.assertIn("otp_request", res.indicators)
        self.assertEqual(res.model_version, "test-v1")

    def test_benign_phrase(self):
        det = KeywordBaselineDetector()
        res = det.predict("Hey are we still meeting for lunch at noon?")
        self.assertEqual(res.risk_score, 0.0)
        self.assertEqual(res.label, "benign")
        self.assertEqual(res.indicators, [])


class TestAlertHysteresis(unittest.TestCase):
    def test_requires_consecutive_windows(self):
        h = AlertHysteresis(threshold=0.7, required_windows=2)
        self.assertFalse(h.should_alert(0.8))
        self.assertTrue(h.should_alert(0.85))
        self.assertFalse(h.should_alert(0.2))
        self.assertFalse(h.should_alert(0.9))


if __name__ == "__main__":
    unittest.main()
