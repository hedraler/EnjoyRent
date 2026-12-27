"""No deployment or database needed for the restore manifest checks."""
import copy
import unittest

from pg_snapshot import _definition, _digest, compare


class RestoreTests(unittest.TestCase):
    def test_literal_enum_cast_after_logical_restore(self):
        before = "a = ANY ((ARRAY['A'::character varying, 'B'::character varying])::text[])"
        after = "a = ANY (ARRAY[('A'::character varying)::text, ('B'::character varying)::text])"
        self.assertEqual(_definition(before), _definition(after))
        self.assertNotEqual(_definition(before), _definition(after.replace("'B'", "'C'")))
        self.assertNotEqual(_definition(before), _definition(before.replace("::text[]", "::varchar[]")))
        self.assertNotEqual(_definition(before), _definition(before.replace("a =", "a <>")))

    def test_reparsed_between_and_changed_bounds(self):
        first = "(arrival_fen >= 0) AND (arrival_fen <= 100000000)"
        second = "(deal_fen >= 0) AND (deal_fen <= 100000000)"
        a = f"CHECK ((({first}) AND ({second})))"
        b = f"CHECK (({first} AND ({second})))"
        self.assertEqual(_definition(a), _definition(b))
        self.assertNotEqual(_definition(a), _definition(b.replace("100000000", "100000001")))
        self.assertNotEqual(_definition(a), _definition(b.replace("AND", "OR")))

    def test_no_values_in_manifest_or_differences(self):
        a = {"tables": {"public.sample": _digest([("private-value",)])},
             "sequences": {"seq": [21, False]}, "objects": {"grants": _digest([("grant",)])}}
        self.assertNotIn("private-value", str(a))
        self.assertEqual(compare(a, copy.deepcopy(a))["rows"], 1)
        for group in a:
            other = copy.deepcopy(a)
            other[group][next(iter(a[group]))] = "private-value"
            with self.assertRaisesRegex(RuntimeError, group) as e:
                compare(a, other)
            self.assertNotIn("private-value", str(e.exception))
        with self.assertRaisesRegex(RuntimeError, "sections"):
            compare(a, {"tables": {}})

    def test_digest_boundaries(self):
        self.assertNotEqual(_digest([("a",), ("bc",)]), _digest([("ab",), ("c",)]))
        self.assertNotEqual(_digest([("a", "b")]), _digest([("a",), ("b",)]))
        self.assertNotEqual(_digest([(None,)]), _digest([("null",)]))
