"""Owner-key preflight checks use only disposable files and simulated SELECT results."""
import hmac
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import MagicMock, patch

from common import DatabaseError
import identity_key


class OwnerKeyTests(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root = Path(folder.name).resolve() / "开发 环境"
        self.cfg = {"OWNER_IDENTITY_KEY_FILE": ".local/keys/owner-identity.key",
                    "MYSQL_DATABASE": "enjoy_rent", "MYSQL_TEST_DATABASE": "enjoy_rent_test"}
        self.path = root / self.cfg["OWNER_IDENTITY_KEY_FILE"]
        self.path.parent.mkdir(parents=True)
        self.pin = root / ".local/windows-dev/owner-identity.sha256"
        self.enterContext(patch.object(identity_key, "ROOT", root))
        self.admin = self.enterContext(patch.object(identity_key, "admin", return_value="local\t74\t74"))
        self.connect = self.enterContext(patch.object(identity_key, "connect"))
        self.connect.side_effect = lambda cfg, test: self.db(test)
        self.states = [(0, None), (0, None)]

    def db(self, test):
        exists, sample = self.states[test]
        connection = MagicMock()
        cursor = connection.__enter__.return_value.cursor.return_value.__enter__.return_value
        cursor.execute.side_effect = lambda sql, *args: self.assertRegex(
            sql.strip(), r"^(?:SELECT\b|START TRANSACTION READ ONLY$)")
        cursor.fetchone.side_effect = [("local", exists), sample]
        return connection

    def test_first_start_allows_uninitialized_other_schema_and_never_replaces_key(self):
        self.admin.return_value = "local\t74\t0"
        identity_key.ensure(self.cfg)
        self.connect.assert_called_once_with(self.cfg, False)
        original = self.path.read_bytes()
        self.assertEqual(32, len(original))
        self.assertTrue(self.pin.is_file())
        identity_key.ensure(self.cfg)
        self.assertTrue(hmac.compare_digest(original, self.path.read_bytes()))

    def test_identity_without_granted_role_in_either_database_blocks_recreation(self):
        for db in (False, True):
            with self.subTest(db=db):
                self.states = [(0, None), (0, None)]
                self.states[db] = (1, None)
                with self.assertRaisesRegex(DatabaseError, "verified owners"):
                    identity_key.ensure(self.cfg, test=not db)
                self.assertFalse(self.path.exists())
                self.assertFalse(self.pin.exists())

    def test_unavailable_or_unexpected_database_cannot_trigger_generation(self):
        for metadata in ("", "local\t0\t74", "other\t74\t74", "local\t74\tunknown"):
            with self.subTest(metadata=metadata):
                self.admin.return_value = metadata
                with self.assertRaises(DatabaseError):
                    identity_key.ensure(self.cfg)
                self.assertFalse(self.path.exists())
        self.admin.side_effect = DatabaseError("unavailable")
        with self.assertRaises(DatabaseError):
            identity_key.ensure(self.cfg)
        self.assertFalse(self.path.exists())

    def test_nondefault_location_requires_an_existing_file(self):
        self.cfg["OWNER_IDENTITY_KEY_FILE"] = str(self.path.with_name("custom.key"))
        with self.assertRaisesRegex(DatabaseError, "Restore"):
            identity_key.ensure(self.cfg)
        self.assertFalse(Path(self.cfg["OWNER_IDENTITY_KEY_FILE"]).exists())
        self.assertFalse(self.pin.exists())

    def test_wrong_key_length_is_rejected_without_overwriting(self):
        for size in (0, 31, 33, 4096):
            with self.subTest(size=size):
                self.path.write_bytes(os.urandom(size))
                with self.assertRaisesRegex(DatabaseError, "32 bytes"):
                    identity_key.ensure(self.cfg)
                self.assertEqual(size, self.path.stat().st_size)
                self.assertFalse(self.pin.exists())

    def test_demo_data_checks_both_databases_before_and_after_first_pin(self):
        original = os.urandom(32)
        self.path.write_bytes(original)
        sample = hmac.digest(original, b"CN_ID:000000000000000002", "sha256").hex()
        self.states = [(1, (2, sample)), (1, (2, "0" * 64))]
        with self.assertRaisesRegex(DatabaseError, "does not match"):
            identity_key.ensure(self.cfg)
        self.assertFalse(self.pin.exists())
        self.states[1] = self.states[0]
        identity_key.ensure(self.cfg)
        self.assertTrue(self.pin.is_file())
        self.assertTrue(hmac.compare_digest(original, self.path.read_bytes()))
        self.states[0] = (1, (2, "0" * 64))
        with self.assertRaisesRegex(DatabaseError, "does not match"):
            identity_key.ensure(self.cfg, test=True)

    def test_missing_or_replaced_pinned_key_cannot_be_regenerated(self):
        identity_key.ensure(self.cfg)
        self.path.rename(self.path.with_name("archived.key"))
        with self.assertRaises(DatabaseError):
            identity_key.ensure(self.cfg)
        self.assertFalse(self.path.exists())
        replacement = os.urandom(32)
        self.path.write_bytes(replacement)
        with self.assertRaisesRegex(DatabaseError, "does not match"):
            identity_key.ensure(self.cfg)
        self.assertTrue(hmac.compare_digest(replacement, self.path.read_bytes()))

    def test_concurrent_creator_cannot_be_overwritten(self):
        other = os.urandom(32)

        def concurrent_creation(*args):
            self.path.write_bytes(other)

        with patch.object(identity_key, "check_databases", side_effect=concurrent_creation):
            with self.assertRaisesRegex(DatabaseError, "concurrent"):
                identity_key.ensure(self.cfg)
        self.assertTrue(hmac.compare_digest(other, self.path.read_bytes()))
        self.assertFalse(self.pin.exists())
