"""Arithmetic tests only. None of the numbers here are measured performance."""
import unittest

from pg_vector_review import CASES, review


def fixture():
    block = dict(queries=500, offered=500, timedOut=0, missed=0, rejected=0, p50ms=20, p95ms=45, p99ms=75,
                 recallAt80=.98)
    cases = {name: block.copy() for name in CASES}
    sample = dict(path="half", queries=100, empty=0, recallAt80=.96, firstExplainIndexes=["semantic_half_g1"])
    quality = {name: {"half": sample.copy()} for name in CASES}
    quality["empty"] = {"half": dict(sample, empty=100, recallAt80=None, path="exact")}
    return dict(dataset={"rows": 1_000_000}, parameters=dict(rows=1_000_000, qps=100, rounds=100, seconds=20),
                topK=80, dimensions=1024, modelCalls=0, hardFilterViolations=0,
                load={"half": dict(block, cases=cases, queries=2000, offered=2000, elapsedSeconds=20,
                                   achievedQps=100)}, quality=quality)


class ReviewTests(unittest.TestCase):
    def test_no_average_hides_class_or_resource_failures(self):
        data = fixture()
        self.assertTrue(review(data, data, "half")["benchmarkTargetsMet"])
        data["dataset"]["rows"] = data["parameters"]["rows"] = 100000
        data["quality"]["city"]["half"]["recallAt80"] = .91
        data["quality"]["broad"]["half"]["firstExplainIndexes"] = []
        data["load"]["half"]["cases"]["budget"]["recallAt80"] = .80
        data["hardFilterViolations"] = 1
        self.assertEqual(set(review(data, data, "half")["reasons"]),
                         {"scale", "eligibilityOrCost", "recall.city", "loadRecall.budget", "missingIndex.broad"})

    def test_dropped_request_is_visible_even_with_fast_successes(self):
        data = fixture()
        stats = data["load"]["half"]
        stats["cases"]["broad"].update(queries=499, rejected=1)
        with self.assertRaises(ValueError):
            review(data, data, "half")
        stats.update(queries=1999, rejected=1, achievedQps=99.95)
        self.assertEqual(review(data, data, "half")["reasons"], ["incomplete", "throughput"])

    def test_empty_set_and_invalid_numbers_cannot_count_as_success(self):
        for name, value in [("empty", 1), ("sparse", float("nan"))]:
            data = fixture()
            data["quality"][name]["half"]["recallAt80"] = value
            with self.assertRaises(ValueError):
                review(data, data, "half")
