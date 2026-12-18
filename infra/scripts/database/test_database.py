"""Offline safety regression tests. Run from the database directory with python -B -m unittest."""
import json
import os
from pathlib import Path
import unittest
from unittest.mock import patch

import backup
import common
import schema
import verification
from demo import seed
from protection import protect


class LocalDatabaseTests(unittest.TestCase):
    def test_empty_plan_does_not_replay_legacy_migrations(self):
        source = schema.source()
        self.assertNotIn("DROP TABLE", source)
        self.assertEqual(73, source.count("CREATE TABLE "))
        self.assertEqual(19, source.count("CREATE TRIGGER "))
        self.assertEqual(1, source.count("CREATE OR REPLACE VIEW "))
        self.assertEqual(1, source.count("CREATE VIEW "))
        self.assertIn("WITH PARSER ngram", source)
        self.assertIn("innodb_ft_enable_stopword = OFF", source)
        self.assertIn("SYSTEM:SIMULATION_CLEARING", source)
        self.assertIn("SYSTEM:PLATFORM_FEE", source)

    def test_reschedule_increment_matches_all_bootstraps(self):
        ddl = (common.SQL / "migrate_booking_reschedule.sql").read_text(encoding="utf-8-sig")
        definition = ddl[ddl.index("CREATE TABLE"):].strip()
        for name in ("create_booking_tables", "enjoy_rent_schema", "enjoy_rent_tables_only"):
            with self.subTest(name=name):
                self.assertIn(definition, (common.SQL / (name + ".sql")).read_text(encoding="utf-8-sig"))

    def test_schema_drift_is_never_migrated(self):
        previous = json.loads(verification.LOCK.read_text())
        del previous["booking_reschedule"]
        previous["booking"] = "different"
        with patch.object(verification, "fingerprint", return_value=(previous, {})), \
                patch.object(verification, "admin") as admin:
            with self.assertRaisesRegex(common.DatabaseError, "Schema drift"):
                verification.check_schema("enjoy_rent", migrate=True)
            admin.assert_not_called()

    def test_previous_version_runs_only_the_two_reviewed_increments(self):
        expected = verification.signatures()
        legacy = verification.signatures(legacy=True)
        previous = dict(legacy)
        previous.pop("booking_reschedule")
        results = [(previous, {}), (legacy, {}), (expected, {"table": 73, "view": 1, "trigger": 19})]
        with patch("builtins.print"), patch.object(verification, "fingerprint", side_effect=results), \
                patch.object(verification, "admin") as admin:
            verification.check_schema("enjoy_rent_test", migrate=True)
            self.assertEqual([call.args[0] for call in admin.call_args_list],
                [(common.SQL / name).read_text(encoding="utf-8-sig") for name in
                 ("migrate_booking_reschedule.sql", "migrate_case_notices.sql")])

    def test_each_archive_format_uses_its_exact_trigger_and_view_version(self):
        self.assertNotEqual(backup.schema_digest(), backup.schema_digest(legacy=True))
        for legacy in (False, True):
            ddl = backup.event_definitions(legacy=legacy)
            self.assertEqual(ddl.count("CREATE TRIGGER"), 18 if legacy else 19)
            self.assertEqual("capture_closed_case_notice" in ddl, not legacy)
            self.assertEqual("CREATE OR REPLACE VIEW" in ddl, not legacy)
            self.assertEqual("idx_case_recipient" in backup.target_schema({}, legacy=legacy), not legacy)

    def test_backup_recognizes_legacy_without_implicitly_upgrading(self):
        state = verification.signatures(legacy=True), {"table": 73, "view": 1, "trigger": 18}
        with patch("builtins.print"), patch.object(verification, "fingerprint", return_value=state), \
                patch.object(verification, "admin") as admin:
            self.assertTrue(verification.check_schema("enjoy_rent_test", allow_legacy=True))
            with self.assertRaises(common.DatabaseError):
                verification.check_schema("enjoy_rent_test")
            admin.assert_not_called()

    def test_interrupted_post_index_backfill_replays_only_data(self):
        state = verification.signatures(), {"table": 73, "view": 1, "trigger": 19}
        with patch("builtins.print"), patch.object(verification, "fingerprint", return_value=state), \
                patch.object(verification, "admin", side_effect=["1", ""]) as admin:
            verification.check_schema("enjoy_rent_test", migrate=True)
            statement = admin.call_args_list[-1].args[0]
            self.assertTrue(statement.strip().startswith("INSERT INTO business_notice_entry"))
            self.assertNotIn("CREATE", statement)
            self.assertIn("sc.status='CLOSED'", statement)

    def test_demo_cannot_send_passwords_to_another_origin(self):
        for flag, base in [(False, "http://127.0.0.1:18088"), (True, "http://127.0.0.1:8088"),
                           (False, "https://example.invalid"), (True, "http://127.0.0.1:18088@host")]:
            with self.subTest(base=base):
                with self.assertRaises(common.DatabaseError):
                    seed({}, flag, base)

    def test_test_prefix_is_not_a_wildcard_for_other_databases(self):
        self.assertEqual(r"enjoy\_rent\_wallet\_test\_", common.grant_name("enjoy_rent_wallet_test_"))

    def test_counter_metadata_cannot_change_ddl(self):
        for invalid in [{"unknown_table": 1}, {"app_user": "1; DROP TABLE app_user"},
                        {"app_user": True}, {"app_user": -1}, {"maintenance_gate": 2}]:
            with self.subTest(metadata=invalid):
                with self.assertRaises(common.DatabaseError):
                    backup.target_schema(invalid)
        self.assertIn("AUTO_INCREMENT=17", backup.target_schema({"app_user": 17}))

    def test_private_files_must_be_below_the_local_storage_root(self):
        for key in ["../other.png", "private/../../.env", "D:/outside.png", "private/injected.jpg"]:
            test = {"file_object": {"columns": ["status", "storage_key", "sha256"],
                                    "rows": [["READY", key, ""]]}}
            with self.assertRaises(common.DatabaseError):
                list(backup.file_hashes(test))

    @unittest.skipUnless(os.name == "nt", "Windows-only DPAPI format")
    def test_corrupt_archives_fail_before_creating_a_database(self):
        import tempfile
        original = b"enjoy-rent encrypted archive test"
        encrypted = protect(original)
        self.assertEqual(original, protect(encrypted, decrypt=True))
        with tempfile.TemporaryDirectory() as folder, patch.object(backup, "admin") as admin:
            file = Path(folder) / "broken.json.gz.dpapi"
            file.write_bytes(encrypted[:-1] + bytes([encrypted[-1] ^ 1]))
            with self.assertRaises(ValueError):
                backup.restore({}, file)
            admin.assert_not_called()

    def test_remote_context_fails_before_a_mysql_command_is_invoked(self):
        common.local_engine.cache_clear()
        with patch.object(common.subprocess, "run") as run:
            run.return_value.returncode = 0
            run.return_value.stdout = b"tcp://example.invalid:2376"
            with self.assertRaises(common.DatabaseError):
                common.admin("SELECT 1")
            run.assert_called_once()
        common.local_engine.cache_clear()


if __name__ == "__main__":
    unittest.main()
