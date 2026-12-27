"""Release checks are offline. Never open a real deployment port or copy a real credential."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import lab
import pg_runtime
import releases
import runner


class PackagedVersionsTests(unittest.TestCase):
    def test_bom_override_missing_and_duplicate_are_rejected(self):
        pins = {"rocketmq-client": "5.3.4", "nacos-client": None}
        nacos = ["BOOT-INF/lib/nacos-client-3.1.1.jar", "BOOT-INF/lib/nacos-client-basic-3.1.1.jar"]
        valid = "BOOT-INF/lib/rocketmq-client-5.3.4.jar"
        old = "BOOT-INF/lib/rocketmq-client-5.3.1.jar"
        resolved = releases._check_libraries("trade", nacos + [valid], pins)
        self.assertEqual(resolved, {"rocketmq-client": "5.3.4", "nacos-client": "3.1.1"})
        for extra in ([], [old], [old, valid], [valid, valid]):
            with self.subTest(extra=extra), self.assertRaisesRegex(RuntimeError, "rocketmq-client"):
                releases._check_libraries("trade", nacos + extra, pins)


class ProfileTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.startPatch(patch.object(lab, "LOCAL", self.root))
        self.startPatch(patch.object(runner, "check"))
        self.startPatch(patch.object(runner, "owned", return_value=None))
        self.startPatch(patch("preflight.listeners", return_value={}))
        self.startPatch(patch.object(pg_runtime.Profile, "verify", return_value={}))
        self.startPatch(patch.object(releases, "check_selected"))
        self.dir = self.root / "pgcloud" / "test"
        self.dir.mkdir(parents=True)
        public = self.root / "test/delegation/search/public"
        public.mkdir(parents=True)
        (public / "vector-worker.pem").write_text("fixture-public-key")
        for service in (*lab.SERVICES, "nacos", "agent"):
            (self.dir / (service + ".secret")).write_text("fixture-" + service + "-/&")
        self.cfg = json.loads((lab.HERE / "pgcloud.example.json").read_text("utf8"))

    def startPatch(self, mock):
        self.addCleanup(mock.stop)
        return mock.start()

    def select(self, **options):
        cfg = dict(self.cfg, **options)
        (self.dir / "candidate.json").write_text(json.dumps(cfg))
        pg_runtime.candidate("test", pin=True)
        return lab.runtime("test")

    def test_default_legacy_and_explicit_gate(self):
        self.assertIsNone(lab.runtime("test"))
        self.assertIsNone(lab.runtime("exercise"))
        (self.dir / "candidate.json").write_text(json.dumps(self.cfg))
        pg_runtime.candidate("test")
        self.assertIsNone(lab.runtime("test"))
        self.assertNotIn("MS_PG_PASSWORD", runner.clean_env())

    def test_scope_and_no_secret_in_launch_record_or_repr(self):
        active = self.select()
        for name in ("gateway", *lab.SERVICES, "agent"):
            v = {}
            if name in lab.SERVICES:
                v["MS_DB_PASSWORD"] = "old"
            runner.apply_targets("test", name, v)
            self.assertEqual("MS_PG_PASSWORD" in v, name == "search")
            self.assertEqual("MS_DB_PASSWORD" in v, name in lab.SERVICES and name != "search")
            self.assertEqual("MS_NACOS_PASSWORD" in v, name != "agent")
            self.assertNotIn("MS_PG_OWNER_PASSWORD", v)
            self.assertNotIn("MS_PG_ADMIN_PASSWORD", v)
            self.assertEqual(v["ER_RELEASE_TARGETS"], active.signature)
        self.assertNotIn("fixture-", repr(active))
        for f in pg_runtime._pins("test"):
            self.assertNotIn("fixture-", f.read_text())

    def test_agent_and_demo_profiles_are_orthogonal(self):
        active = self.select(postgres={"trade":"a", "wallet":"a", "agent":"b"*64, "search":"c"},
                             vectors="pgvector", plan="float32")
        trade = {"SPRING_PROFILES_ACTIVE":"demo"}
        active.runtime("trade", trade)
        self.assertEqual(trade["SPRING_PROFILES_ACTIVE"], "demo,cloud,postgresql")
        agent = {"RENT_MILVUS_PASSWORD_FILE":"old", "RENT_MODEL_SECRET":"old", "RENT_INDEX_DIR":"old"}
        active.runtime("agent", agent)
        self.assertNotIn("RENT_MILVUS_PASSWORD_FILE", agent)
        self.assertNotIn("RENT_MODEL_SECRET", agent)
        self.assertIn("%2F%26@", agent["RENT_AGENT_POSTGRES_URL"])
        self.assertNotIn("MS_NACOS_PASSWORD", agent)
        self.assertEqual(agent["RENT_VECTORS"], "offline")
        search = {}
        active.runtime("search", search)
        self.assertEqual(search["MS_SEMANTIC_SLOT"], "active")

    def test_cloud_query_and_rank_are_scoped_to_selected_agent(self):
        active = self.select(modelAccess="cloud", vectors="pgvector", plan="half")
        for service in ("gateway", *lab.SERVICES, "agent"):
            inherited = {"DASHSCOPE_API_KEY", "RENT_MODEL_SECRET", "RENT_INDEX_DOCUMENTS", "RENT_REPLAY_CAPTURE"}
            variables = dict.fromkeys(inherited, "untrusted")
            active.runtime(service, variables)
            self.assertFalse(inherited.intersection(variables))
            if service == "agent":
                self.assertEqual(variables["RENT_VECTORS"], "cloud")
                self.assertEqual(variables["RENT_RERANK"], "1")
            else:
                self.assertNotIn("RENT_VECTORS", variables)
        self.assertEqual(self.select(vectors="off", modelAccess="cloud").model_access, "offline")

    def test_legacy_targets_never_opt_in_and_unknown_mode_is_rejected(self):
        self.cfg.pop("modelAccess")
        for value in ("existing", "offline"):
            legacy = self.select(billing=value)
            self.assertEqual(legacy.model_access, "offline")
            self.assertEqual(legacy.config["billing"], value)
        for options in (dict(billing="cloud"), dict(billing="existing", modelAccess="cloud"),
                        dict(modelAccess=True), dict(modelAccess=[]), dict(modelAccess="enabled")):
            with self.subTest(options=options), self.assertRaises(RuntimeError):
                self.select(**options)

    def test_running_agent_mode_must_match_profile(self):
        self.select(modelAccess="cloud", vectors="pgvector", plan="half")
        health = dict(mode="enjoyrent", parser="local", vectors="cloud",
                      index=dict(environment="test", rerank="qwen3-rerank"))
        runner.check_agent_mode(health, "test")
        for invalid in (dict(vectors="offline"), dict(parser="qwen"), dict(mode="demo"),
                        dict(index=dict(environment="test", rerank="off")),
                        dict(index=dict(environment="dev", rerank="qwen3-rerank"))):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                runner.check_agent_mode(dict(health, **invalid), "test")
        self.select(modelAccess="offline")
        runner.check_agent_mode(dict(health, vectors="offline", index=dict(environment="test", rerank="off")), "test")

    def test_no_unrequested_old_service_restart(self):
        legacy = lab.required_middleware("test")
        self.assertTrue(lab.VECTOR_SERVICES <= legacy)
        self.assertIn("mysql", legacy)
        self.select(vectors="shadow", plan="exact")
        self.assertEqual(legacy, lab.required_middleware("test"))
        self.select(vectors="pgvector", plan="half")
        self.assertEqual(legacy - lab.VECTOR_SERVICES, lab.required_middleware("test"))
        all_pg = {s: self.cfg["postgres"].get(s, "snapshot") for s in lab.SERVICES}
        self.select(vectors="off", plan="off", postgres=all_pg)
        self.assertEqual(legacy - lab.VECTOR_SERVICES - {"mysql"}, lab.required_middleware("test"))
        self.assertEqual(legacy, lab.required_middleware("dev"))

    def test_staged_vector_release_preserves_control_and_pins_the_percent(self):
        stamps = set()
        for portion in (5, 25, 100):
            profile = self.select(vectors="pgvector", plan="half", pgvectorPercent=portion)
            stamps.add(profile.signature)
            self.assertEqual(lab.VECTOR_SERVICES <= lab.required_middleware("test"), portion < 100)
            variables = {"RENT_MILVUS": "1", "RENT_INDEX_DIR": "control"}
            profile.runtime("agent", variables)
            self.assertEqual(variables["RENT_PGVECTOR_PERCENT"], str(portion))
            self.assertEqual("RENT_INDEX_DIR" in variables, portion < 100)
            self.assertEqual(variables["RENT_MILVUS"], "1" if portion < 100 else "0")
            self.assertNotIn("RENT_MODEL_SECRET", variables)
        self.assertEqual(len(stamps), 3)
        for wrong in (0, 4, True, 25.0, 29, "5", 200):
            with self.assertRaises(RuntimeError):
                self.select(vectors="pgvector", plan="float32", pgvectorPercent=wrong)
        with self.assertRaises(RuntimeError):
            self.select(vectors="shadow", plan="float32", pgvectorPercent=5)

    def test_incomplete_targets_fail_closed(self):
        for bad in [dict(environment="dev"), dict(extra=True), dict(postgres={"wallet":"copy"}),
                    dict(postgres={"search":"empty"}), dict(targets=["gateway"]), dict(discovery=False),
                    dict(postgres={"agent":"unknown"}), dict(vectors="shadow"), dict(vectors="bad")]:
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                self.select(**bad)

    def test_changed_secret_or_missing_pin_is_not_mysql_fallback(self):
        self.select()
        (self.dir / "search.secret").write_text("changed")
        with self.assertRaises(RuntimeError):
            lab.runtime("test")
        pg_runtime._pins("test")[0].unlink()
        with self.assertRaises(RuntimeError):
            lab.runtime("test")

    def test_refuse_live_pin_and_blind_reversal(self):
        with patch.object(runner, "owned", return_value=object()), self.assertRaises(RuntimeError):
            self.select()
        self.select()
        with self.assertRaises(RuntimeError):
            self.select(postgres={})
        with self.assertRaises(RuntimeError):
            self.select(postgres={"search":"other"})

    def test_old_gateway_cannot_ignore_pinned_capabilities(self):
        active = self.select(plan="float32")
        jar = self.root / "old-gateway.jar"
        with ZipFile(jar, "w") as archive:
            archive.writestr("BOOT-INF/classes/routes.tsv", "GET\t/api/properties\tsearch")
        with self.assertRaisesRegex(RuntimeError, "cloud support"):
            releases.require_capabilities(active, {"gateway": jar})
        with ZipFile(jar, "a") as archive:
            archive.writestr("BOOT-INF/lib/enjoy-discovery-1.jar", "")
            archive.writestr("BOOT-INF/classes/com/enjoyrent/edge/EdgeFlow.class", "")
        with self.assertRaisesRegex(RuntimeError, "vector callback"):
            releases.require_capabilities(active, {"gateway": jar})

    def test_jar_dialects_have_separate_release_histories(self):
        jar = self.root / "artifact.jar"
        with ZipFile(jar, "w") as archive:
            archive.writestr("BOOT-INF/classes/db/migration/V001__mysql.sql", "mysql")
            for name in ["enjoy-discovery","postgresql","enjoy-platform"]:
                archive.writestr("BOOT-INF/lib/" + name + "-example.jar", "test")
            archive.writestr("BOOT-INF/classes/db/postgresql/migration/V001__pg.sql", "pg")
        self.assertEqual(set(releases.versions(jar)), {"V001__mysql"})
        self.assertEqual(set(releases.versions(jar, postgres=True)), {"V001__pg"})
        self.select()
        with patch.object(pg_runtime.Profile, "history", return_value={"V001__pg":"wrong"}), \
             patch.object(lab, "SERVICES", ("search",)), self.assertRaisesRegex(RuntimeError,"PostgreSQL"):
            releases.compatible("test", {"search":jar})
