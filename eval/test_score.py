import json
import unittest
from pathlib import Path

from score import read, score


def payload(*lines):
    return {"orders": [{"items": group} for group in lines]}


APPLE = {"name": "苹果", "quantity": 2, "unit": "箱", "skuId": "0001"}


class ScoreTest(unittest.TestCase):
    def test_demo_no_payload_leak(self):
        root = Path(__file__).resolve().parent
        report = score(read(root / "gold.json"), read(root / "predicted.json"))
        self.assertEqual(report["items"]["missing"], 1)
        self.assertEqual(report["orders"]["accuracy"], 0.5)
        self.assertEqual(report["items"]["accuracy"], 0.333333)
        self.assertEqual(report["sku"]["precision"], 1.0)
        self.assertEqual(report["sku"]["recall"], 0.333333)
        self.assertNotIn("虚构门店", json.dumps(report, ensure_ascii=False))

    def test_unknown_or_empty_is_not_success(self):
        report = score(payload([{}], []), payload([{}], []))
        self.assertEqual(report["items"]["correct"], 0)
        self.assertEqual(report["orders"]["correct"], 0)
        self.assertEqual(report["fields"]["name"]["correct"], 0)
        self.assertIsNone(report["fields"]["address"]["accuracy"])
        self.assertIsNone(report["sku"]["precision"])
        self.assertIsNone(score(payload(), payload())["orders"]["accuracy"])
        empty_quantity = [dict(APPLE, quantity="未知")]
        self.assertEqual(score(payload(empty_quantity), payload(empty_quantity))["items"]["correct"], 0)

    def test_extra_and_missing_across_distinct_orders(self):
        report = score(payload([APPLE, APPLE], [APPLE]), payload([APPLE], [APPLE, APPLE], [APPLE]))
        self.assertEqual(report["items"]["assessed"], 5)
        self.assertEqual(report["items"]["extra"], 2)
        self.assertEqual(report["items"]["missing"], 1)
        self.assertEqual(report["orders"]["extra"], 1)
        self.assertEqual(report["orders"]["correct"], 0)
        self.assertEqual(score(payload([APPLE]), payload())["orders"]["missing"], 1)

    def test_do_not_reward_guesses_or_wrong_codes(self):
        for actual in [dict(APPLE, amount=5), dict(APPLE, skuId="1"), dict(APPLE, unit=None)]:
            report = score(payload([APPLE]), payload([actual]))
            self.assertEqual(report["items"]["correct"], 0)
            self.assertEqual(report["orders"]["correct"], 0)

    def test_ambiguous_candidate_never_counts_as_recommendation(self):
        proposal = payload([APPLE])
        proposal["matches"] = [[{"status": "AMBIGUOUS", "skuId": "0001"}]]
        self.assertEqual(score(payload([APPLE]), proposal)["sku"]["suggested"], 0)
        proposal["matches"] = [[]]
        with self.assertRaises(ValueError):
            score(payload([APPLE]), proposal)

    def test_prices_have_decimal_semantics_and_numbers_are_not_identifiers(self):
        expected = payload([dict(APPLE, unitPrice="0.50")])
        self.assertEqual(score(expected, payload([dict(APPLE, unitPrice=0.5)]))["orders"]["correct"], 1)
        self.assertEqual(score(expected, payload([dict(APPLE, unitPrice=0.501)]))["orders"]["correct"], 0)
        self.assertEqual(score(payload([APPLE]), payload([dict(APPLE, skuId=1)]))["sku"]["correct"], 0)

    def test_reviewed_gold_uses_final_sku_and_edited_prediction_is_refused(self):
        verified = payload([APPLE])
        verified["matches"] = [[{"status": "AMBIGUOUS", "skuId": None}]]
        verified["review"] = {"edited": True}
        self.assertEqual(score(verified, payload([APPLE]))["sku"]["correct"], 1)
        with self.assertRaises(ValueError):
            score(verified, verified)

    def test_async_result_requires_finished_task(self):
        data = payload([APPLE])
        success = {"status": "SUCCEEDED", "result": data}
        self.assertEqual(score(data, success)["orders"]["correct"], 1)
        with self.assertRaises(ValueError):
            score(data, {"status": "QUEUED", "result": None})
