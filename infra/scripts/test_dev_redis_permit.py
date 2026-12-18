"""Offline checks for development permits and disposable Docker ownership."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("topology", Path(__file__).with_name("Test-SentinelTopology.py"))
topology = importlib.util.module_from_spec(spec)
spec.loader.exec_module(topology)


class LocalDockerTargetTest(unittest.TestCase):
    pipe = b"npipe:////./pipe/dockerDesktopLinuxEngine\r\n"

    def setUp(self):
        topology.local_engine.cache_clear()
        self.addCleanup(topology.local_engine.cache_clear)

    def test_wrong_or_ambiguous_endpoint_stops_before_container_commands(self):
        for code, reply in [(0, b"tcp://example.invalid:2376"), (0, b""), (0, self.pipe * 2), (1, self.pipe)]:
            with self.subTest(code=code, reply=reply):
                result = subprocess.CompletedProcess([], code, stdout=reply)
                with patch.object(topology.subprocess, "run", return_value=result) as invoke:
                    with self.assertRaisesRegex(SystemExit, "Linux engine pipe"):
                        topology.docker("run", "fixture")
                    self.assertEqual(invoke.call_count, 1)
                    self.assertEqual(invoke.call_args.args[0][:4], ["docker", "context", "inspect", "desktop-linux"])

    def test_unavailable_context_fails_closed(self):
        with patch.object(topology.subprocess, "run", side_effect=subprocess.TimeoutExpired("docker", 15)) as invoke:
            with self.assertRaisesRegex(SystemExit, "Linux engine pipe"):
                topology.docker("rm", "-f", "fixture")
            self.assertEqual(invoke.call_count, 1)

    def test_valid_context_checks_once_and_scopes_creation_to_project(self):
        root = Path("enjoy-sentinel-fixture")
        replies = [subprocess.CompletedProcess([], 0, stdout=data) for data in
                   (self.pipe, "a" * 64, "enjoy-rent-dev|enjoy-sentinel-fixture")]
        with patch.object(topology.subprocess, "run", side_effect=replies) as invoke:
            managed = topology.start_container("redis:7.4", root, range(30000, 30006))
            topology.verify_container(managed, root)
            self.assertEqual(invoke.call_count, 3)
            create, inspect = [call.args[0] for call in invoke.call_args_list[1:]]
            self.assertEqual(create[:4], ["docker", "--context", "desktop-linux", "run"])
            self.assertIn("enjoyrent.sentinel.project=enjoy-rent-dev", create)
            self.assertIn("enjoyrent.sentinel.run=enjoy-sentinel-fixture", create)
            self.assertEqual(inspect[:4], ["docker", "--context", "desktop-linux", "inspect"])

    def test_wrong_project_or_run_cannot_stop_a_container_or_delete_inventory(self):
        with tempfile.TemporaryDirectory(prefix="enjoy-sentinel-") as tmp:
            root = Path(tmp).resolve()
            state = root / "inventory.json"
            state.write_text(json.dumps({"root": str(root), "nodes": {},
                                         "docker": {"id": "a" * 64, "label": root.name}}), encoding="ascii")
            for labels in ("other|" + root.name, "enjoy-rent-dev|other"):
                with self.subTest(labels=labels), patch.object(sys, "argv", ["tool", "stop", "--state", str(state)]), \
                        patch.object(topology, "docker", return_value=labels) as invoke, \
                        patch.object(topology.shutil, "rmtree") as remove, \
                        patch.object(topology, "set_target"):
                    with self.assertRaisesRegex(ValueError, "unrelated Docker container"):
                        topology.main()
                    self.assertEqual(invoke.call_count, 1)
                    self.assertEqual(invoke.call_args.args[0], "inspect")
                    remove.assert_not_called()
                    self.assertTrue(state.exists())


class SentinelVoteTest(unittest.TestCase):
    """只有能明确证明未处于时钟保护期的独立哨兵才计入本次新许可。"""

    def attempt(self, healthy):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "permit.properties"
            path.write_bytes(b"old")
            peers = [("127.0.0.1", port) for port in (27379, 27380, 27381)]

            def answer(port, request, **_):
                if request[0] == "SENTINEL":
                    return [["flags", "master", "role-reported", "master", "quorum", "2",
                             "ip", "127.0.0.1", "port", "17379", "runid", "a" * 40, "config-epoch", "5"]]
                if request == ("INFO", "sentinel"):
                    return [healthy.get(port, "sentinel_tilt:1\r\n")]
                if request == ("INFO", "server"):
                    return ["run_id:" + ("a" if port == 17379 else str(port - 27378)) * 40 + "\r\n"]
                if request == ("INFO", "replication"):
                    return ["role:master\r\n"]
                self.fail("unexpected Redis call")

            def once(probe):
                result = probe()
                if not result:
                    raise TimeoutError("no stable quorum")
                return result

            with patch.object(topology, "commands", side_effect=answer), patch.object(topology, "wait_for", side_effect=once):
                try:
                    result = topology.write_grant(peers, path)
                except TimeoutError:
                    self.assertEqual(path.read_bytes(), b"old")
                    return False
                self.assertEqual(result["configEpoch"], "5")
                self.assertNotEqual(path.read_bytes(), b"old")
                return True

    def test_tilt_and_unknown_states_cannot_sign_a_new_grant(self):
        for status in ("sentinel_tilt:1\r\n", "", "sentinel_tilt:01\r\n"):
            with self.subTest(status=status):
                self.assertFalse(self.attempt({27379: "sentinel_tilt:0\r\n", 27380: status}))

    def test_two_distinct_stable_sentinels_can_confirm_primary(self):
        self.assertTrue(self.attempt({27379: "sentinel_tilt:0\r\n", 27381: "# Sentinel\r\nsentinel_tilt:0\r\n"}))


class RestoreDevPermitTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "permit.properties"
        self.old = dict(runId="a" * 40, configEpoch="0", recoveryId="old")
        self.path.write_bytes(self.encode(self.old))

    @staticmethod
    def encode(grant):
        return "".join(f"{k}={v}\n" for k, v in grant.items()).encode("ascii")

    def restore(self, issue):
        with patch.object(topology, "write_grant", side_effect=issue):
            return topology.restore_after_restart([], self.path, "enjoy-cache", "fixture")

    def issue(self, grant):
        def verified(_peers, candidate, _master, _password, _sentinel_password=None):
            candidate.write_bytes(self.encode(grant))
            return grant
        return verified

    def test_new_primary_or_epoch_replaces_grant_and_repeat_keeps_sessions(self):
        for change in (dict(runId="b" * 40), dict(configEpoch="1")):
            with self.subTest(change=change):
                self.path.write_bytes(self.encode(self.old))
                new = {**self.old, **change, "recoveryId": "new"}
                self.assertTrue(self.restore(self.issue(new)))
                self.assertEqual(self.path.read_bytes(), self.encode(new))
                self.assertFalse(self.restore(self.issue({**new, "recoveryId": "unused"})))
                self.assertEqual(self.path.read_bytes(), self.encode(new))

    def test_quorum_failure_preserves_file(self):
        with self.assertRaises(TimeoutError):
            self.restore(TimeoutError("no quorum"))
        self.assertEqual(self.path.read_bytes(), self.encode(self.old))

    def test_operator_update_during_verification_is_preserved(self):
        other = self.encode({**self.old, "recoveryId": "operator"})
        def concurrent(*args):
            self.path.write_bytes(other)
            return self.issue({**self.old, "runId": "b" * 40})(*args)
        with self.assertRaises(RuntimeError):
            self.restore(concurrent)
        self.assertEqual(self.path.read_bytes(), other)

    def test_withdrawn_or_malformed_grant_is_not_reissued(self):
        self.path.unlink()
        with self.assertRaises(FileNotFoundError):
            self.restore(AssertionError("verification should not be called"))
        self.assertFalse(self.path.exists())
        self.path.write_bytes(b"invalid")
        with self.assertRaises(ValueError):
            self.restore(AssertionError("verification should not be called"))
        self.assertEqual(self.path.read_bytes(), b"invalid")


if __name__ == "__main__":
    unittest.main()
