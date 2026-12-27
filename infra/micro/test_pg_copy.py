"""Check old/new snapshot column matching without accessing any customer data."""
import unittest
from unittest.mock import MagicMock

from pg_copy import shape


def catalogs(mysql_click=False, pg_click=False, has_click=False):
    pg = MagicMock()
    source = MagicMock()
    cursor = source.cursor.return_value.__enter__.return_value
    cursor.__iter__.side_effect = [
        iter([("id", "")] + ([("click_id", "")] if mysql_click else [])), iter([("id",)])
    ]

    def query(statement, *_):
        if "information_schema.columns" in statement:
            rows = MagicMock()
            rows.fetchall.return_value = [("id", "int8", "YES")] + ([("click_id", "varchar", "NO")] if pg_click else [])
            return rows
        if "SELECT EXISTS" in statement:
            rows = MagicMock()
            rows.fetchone.return_value = (has_click,)
            return rows
        if "pg_index" in statement:
            return [("id",)]
        if not statement.startswith("ALTER TABLE promotion_touch"):
            raise AssertionError("Unexpected statement")

    pg.execute.side_effect = query
    return pg, source


class ClickIdSnapshotTests(unittest.TestCase):
    def test_load_adds_column_only_for_new_source_before_v005(self):
        pg, source = catalogs(mysql_click=True)
        cols, primary = shape(pg, source, "promotion_touch", loading=True)
        pg.execute.assert_any_call("ALTER TABLE promotion_touch ADD COLUMN click_id varchar(36)")
        self.assertEqual(cols, [("id", "int8", "YES"), ("click_id", "varchar", "NO")])
        self.assertEqual(primary, [0])

    def test_verify_does_not_modify_schema_or_ignore_other_differences(self):
        for name in ("promotion_touch", "other_table"):
            pg, source = catalogs(mysql_click=True)
            with self.assertRaisesRegex(RuntimeError, "Unmapped columns"):
                shape(pg, source, name, loading=name != "promotion_touch")
            self.assertFalse(any(c.args[0].startswith("ALTER") for c in pg.execute.call_args_list))

    def test_legacy_snapshot_ignores_only_empty_click_ids(self):
        pg, source = catalogs(pg_click=True)
        self.assertEqual(shape(pg, source, "promotion_touch"), ([("id", "int8", "YES")], [0]))
        pg, source = catalogs(pg_click=True, has_click=True)
        with self.assertRaisesRegex(RuntimeError, "Unexpected click IDs"):
            shape(pg, source, "promotion_touch")

    def test_verify_new_source_and_target_includes_click_id_in_digest(self):
        pg, source = catalogs(mysql_click=True, pg_click=True)
        cols, _ = shape(pg, source, "promotion_touch")
        self.assertEqual([name for name, *_ in cols], ["id", "click_id"])
