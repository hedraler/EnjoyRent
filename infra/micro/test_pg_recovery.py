"""Guardrails for the optional physical drill, without Docker, PostgreSQL or secrets."""
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

from pg_recovery import Drill, PRIMARY, guard, verify_markers


class RecoveryTests(unittest.TestCase):
    def test_only_labelled_random_exercise(self):
        scope = "er-pg-pilot-0123456789ab"
        pilot = SimpleNamespace(scope=scope, recovery=True, docker_env={"ER_PG_SCOPE": scope},
                                report={"environment": "exercise", "scope": scope}, check_ownership=Mock())
        guard(pilot)
        pilot.check_ownership.assert_called_once_with(complete=True)
        for change in [dict(recovery=False), dict(scope="er-ms-261218-test"), dict(docker_env={}),
                       dict(report={"scope": scope, "environment": "test"}), dict(report={"environment": "exercise"})]:
            with self.assertRaises(RuntimeError):
                guard(SimpleNamespace(**(vars(pilot) | change)))
        self.assertEqual(1, pilot.check_ownership.call_count)

    def test_source_or_wrong_node_cannot_be_a_process_target(self):
        drill = object.__new__(Drill)
        drill.running = {PRIMARY: "primary"}
        drill.command = Mock()
        for node in ("source", "../primary", "/var/lib/postgresql", "restore", "reseed"):
            with self.assertRaises(RuntimeError):
                drill.stop(node)
            with self.assertRaises(RuntimeError):
                drill.start(node)
        with self.assertRaises(RuntimeError):
            drill.backup("primary", "source")
        drill.command.assert_not_called()

    def test_both_domains_must_have_only_the_expected_acknowledgments(self):
        self.assertEqual(4, verify_markers({"wallet": [1, 2], "trade": [1, 2]}, [1, 2]))
        for invalid in ({"wallet": [1]}, {"trade": [1, 2], "wallet": [1]},
                        {"wallet": [1, 1], "trade": [1]}, {"trade": [1], "wallet": []}):
            with self.assertRaises(RuntimeError):
                verify_markers(invalid, [1])
