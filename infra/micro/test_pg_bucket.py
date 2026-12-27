"""Verify the frozen routing map without connecting to a database."""
import unittest
from unittest.mock import MagicMock

import pg_bucket


class BucketMapTests(unittest.TestCase):
    def setUp(self):
        self.name = "social_notification"
        self.tables = {"shard_map", *(f"{self.name}_{n:02d}" for n in range(4))}
        self.routes = [(self.name, n, n % 4, 1) for n in range(256)]

    def read(self, routes):
        source = MagicMock()
        source.cursor.return_value.__enter__.return_value.__iter__.return_value = routes
        return pg_bucket.placements(source, self.tables)

    def test_non_default_source_is_preserved(self):
        slot = pg_bucket.bucket(100103)
        self.assertEqual(slot, 4)
        self.routes[slot] = (self.name, 4, 3, 12)
        placement = self.read(self.routes)
        key, mapping, part = placement["social_notification_03"]
        self.assertEqual((key, mapping[slot], part), ("recipient_user_id", 3, 3))
        self.assertNotEqual(placement["social_notification_00"][2], mapping[slot])
        self.assertEqual(pg_bucket.placements(None, {"plain"}), {})

    def test_incomplete_duplicated_and_out_of_range_rows_are_rejected(self):
        for last in ([], [self.routes[4]], [("unknown", 255, 0, 0)], [(self.name, 256, 0, 1)],
                     [(self.name, 255, -1, 0)], [(self.name, 255, 4, 0)], [(self.name, 255, 1, -1)]):
            with self.subTest(last=last), self.assertRaises(RuntimeError):
                self.read(self.routes[:-1] + last)
        self.tables.remove("social_notification_01")
        with self.assertRaisesRegex(RuntimeError, "Missing physical partition"):
            self.read(self.routes)

    def test_no_implicit_shard_for_an_invalid_account(self):
        for user in (True, None, 0, -1, 2**63, "1"):
            with self.subTest(user=user), self.assertRaises(ValueError):
                pg_bucket.bucket(user)
