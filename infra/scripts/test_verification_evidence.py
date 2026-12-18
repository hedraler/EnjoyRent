"""离线检查验收记录之间的一致性。样本只在内存构造，不访问项目的真实联调数据。"""
import importlib.util
import io
import struct
import unittest
import zlib
from pathlib import Path
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("evidence", Path(__file__).with_name("Check-VerificationEvidence.py"))
evidence = importlib.util.module_from_spec(spec)
spec.loader.exec_module(evidence)


class VerificationEvidenceTest(unittest.TestCase):
    def test_same_browser_run_and_order(self):
        run = "cd1b680a-d309-4d3f-84bd-a055abd29736"
        data = {"steps": ["first", "last"], "checkpoints": ["a", "b"], "apiResponses": 24}
        trace = (f"CROSS_ROLE RUN {run}\nCROSS_ROLE STEP first\nCROSS_ROLE CHECK a\n"
                 "CROSS_ROLE STEP last\nCROSS_ROLE CHECK b\nCROSS_ROLE FINISHED 2 steps 24 API responses 0 errors\n")
        evidence.check_trace(trace, run, data)
        for change in (trace.replace(run, "other"), trace.replace("first", "last"),
                       trace.replace("CHECK a", "CHECK b"), trace.replace("24 API", "23 API"),
                       trace.replace("0 errors", "1 errors"), trace + trace):
            with self.subTest(trace=change), self.assertRaises(ValueError):
                evidence.check_trace(change, run, data)

    def test_maven_counts_must_agree(self):
        step = {"name": "backend-package", "tests": 2, "failures": 0, "errors": 0, "skipped": 0}
        trace = "[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD SUCCESS\n"
        evidence.check_totals(trace, step)
        for change in (trace.replace("2", "1"), trace.replace("Skipped: 0", "Skipped: 1"),
                       trace.replace("SUCCESS", "FAILURE"), trace + trace):
            with self.subTest(trace=change), self.assertRaises(ValueError):
                evidence.check_totals(change, step)

    def test_both_clients_must_keep_the_new_session(self):
        step = {"name": "session-live-tabs", "passed": 2}
        trace = "".join(f"SESSION_LIVE {client} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\n"
                        for client in ("user", "admin"))
        evidence.check_totals(trace, step)
        for change in (trace.replace("admin", "user"), trace.replace("401", "200"),
                       trace.replace("issues 0", "issues 1"), trace + "SESSION_ERROR admin"):
            with self.subTest(trace=change), self.assertRaises(ValueError):
                evidence.check_totals(change, step)

    def test_queued_logout_must_preserve_both_sessions_without_sending(self):
        step = {"name": "session-live-tabs", "passed": 2, "queued": 2}
        trace = "".join(f"SESSION_LIVE {c} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\n"
                        f"SESSION_QUEUE {c} requests 0 previous 200 current 200 preserved cleaned 401 issues 0\n"
                        for c in ("user", "admin"))
        evidence.check_totals(trace, step)
        for change in (trace.replace("requests 0", "requests 1"), trace.replace("previous 200", "previous 401"),
                       trace.replace("QUEUE admin", "QUEUE user"), trace.replace("SESSION_QUEUE", "OTHER")):
            with self.subTest(trace=change), self.assertRaises(ValueError):
                evidence.check_totals(change, step)
        with self.assertRaises(ValueError):
            evidence.check_totals(trace, {"name": "session-live-tabs", "passed": 2})

    def test_live_logs_reject_proxy_errors_even_with_passing_totals(self):
        trace = "".join(f"SESSION_LIVE {c} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\n"
                        for c in ("user", "admin"))
        for error in ("ws proxy error:", "ws proxy socket error:", "http proxy error:"):
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, "代理"):
                evidence.check_totals("13:40:40 [vite] " + error + " read ECONNRESET\n" + trace,
                                      {"name": "session-live-tabs", "passed": 2}, 2)
        with self.assertRaisesRegex(ValueError, "代理"):
            evidence.check_totals("http proxy error:\nMeasurements 100 checks 100 issues 0\n",
                                  {"name": "admin-live-views", "views": 100}, 4)

    def test_session_connections_and_explicit_logout_must_match(self):
        trace = "".join(f"SESSION_LIVE {c} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\n"
                        f"SESSION_QUEUE {c} requests 0 previous 200 current 200 preserved cleaned 401 issues 0\n"
                        for c in ("user", "admin"))
        final = "".join(f"SESSION_CLOSE {c} logout 200 previous 200 current 401 tabs 2 issues 0\n"
                        for c in ("user", "admin"))
        socket = "SESSION_SOCKET user opened 6 authenticated 6 closed 6 issues 0\n"
        old = {"name": "session-live-tabs", "passed": 2, "queued": 2}
        step = old | {"loggedOut": 2, "sockets": 6}
        evidence.check_totals(trace, old, 3)
        evidence.check_totals(trace + final + socket, step, 4)
        for change in (trace, trace + final, trace + socket, trace + final + socket * 2,
                       trace + final.replace("admin", "user") + socket, trace + final * 2 + socket,
                       trace + final.replace("current 401", "current 200") + socket,
                       trace + final + socket.replace("authenticated 6", "authenticated 3"),
                       trace + final + socket.replace("closed 6", "closed 5")):
            with self.subTest(change=change), self.assertRaises(ValueError):
                evidence.check_totals(change, step, 4)
        for invalid in (old, step | {"loggedOut": 1}, step | {"sockets": 5}):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                evidence.check_totals(trace + final + socket, invalid, 4)

    def test_new_summary_cannot_skip_session_verification(self):
        summary = {"formatVersion": 2, "run": "20261216-012345-678", "completed": True, "stage": "All",
                   "live": True, "database": True, "browser": True, "steps": [{"name": n} for n in evidence.STEPS]}
        with patch.object(evidence, "read", return_value=summary), self.assertRaisesRegex(ValueError, "缺少分项"):
            evidence.verify(summary["run"])

    def test_invalid_location_rejected_before_reading_files(self):
        with patch.object(evidence, "read", side_effect=AssertionError("不应读取目录")):
            for run in ("../verify-old", "20261216-000000-01", "20261216-000000-001/other"):
                with self.subTest(run=run), self.assertRaises(ValueError):
                    evidence.verify(run)
            with self.assertRaises(ValueError):
                evidence.cross_role({"crossRoleEvidence": "../another"})

    def test_wrong_ledger_rejected_before_reading_images(self):
        step = {"crossRoleEvidence": ".local/it-browser/cross-role-" + "a" * 36,
                "crossRoleSteps": 35, "crossRoleResponses": 99, "crossRoleCheckpoints": 11}
        data = {"passed": True, "failures": [], "steps": list(range(35)), "apiResponses": 99,
                "checkpoints": ["admin", "identity", "published", "accepted", "paid", "arrived",
                                "draft", "review", "disputed", "settle", "complete"],
                "owner": {"availableFen": 48000, "ledgerAvailableFen": 48001}}
        with patch.object(evidence, "read", return_value=data), self.assertRaisesRegex(ValueError, "余额不符"):
            evidence.cross_role(step)

    def test_duplicate_width_and_missing_state(self):
        row = {"width": 320, "name": "list", "overflow": [], "errors": 0, "brokenImages": 0, "scrollWidth": 320}
        data = {"checks": [row, row], "errors": []}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png"):
            with self.assertRaisesRegex(ValueError, "重复"):
                evidence.views(Path("."), {320, 390}, 2)

    def test_room_views_require_named_snapshots_and_consistent_counts(self):
        row = {"width": 320, "name": "bookings", "overflow": [], "errors": 0,
               "brokenImages": 0, "scrollWidth": 320, "bookings": {"records": 5, "named": 2, "issues": []}}
        second = {**row, "width": 390}
        data = {"checks": [row, second], "errors": []}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png"):
            evidence.views(Path("."), {320, 390}, 2, version=4)
            for change in ({"records": 4}, {"named": 0}, {"named": 6}, {"issues": [[0, ".booking-unit"]]}):
                second["bookings"] = {**row["bookings"], **change}
                with self.subTest(change=change), self.assertRaisesRegex(ValueError, "预约"):
                    evidence.views(Path("."), {320, 390}, 2, version=4)
            del second["bookings"]
            with self.assertRaisesRegex(ValueError, "预约"):
                evidence.views(Path("."), {320, 390}, 2, version=4)

    def test_room_booking_log_is_required_for_new_records(self):
        label = "ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390\n"
        log = "../.local/admin-actions/demo/ 30 checks 0 errors PASS"
        step = {"name": "admin-live-decisions", "checks": 30, "roomBookings": 2}
        evidence.check_totals(label + log, step, 4)
        for bad in (log, label * 2 + log, label.replace("unpaid 2", "unpaid 1") + log):
            with self.assertRaisesRegex(ValueError, "分间"):
                evidence.check_totals(bad, step, 4)
        evidence.check_totals(log.replace("30", "25"), {"name": step["name"], "checks": 25}, 3)

    def test_room_booking_evidence_distinguishes_units_and_cancellation(self):
        first = {"id": 23, "propertyId": 4, "unitId": 7, "status": "CANCELLED", "payment": "NONE"}
        other = {**first, "id": 24, "unitId": 8}
        with patch.object(evidence, "check_png") as png:
            evidence.check_room_bookings(Path("."), [first, other])
            self.assertEqual([args.args[2] for args in png.call_args_list], [320, 390])
            for change in ({"id": 23}, {"unitId": 7}, {"propertyId": 9}, {"status": "REQUESTED"},
                           {"payment": "PAID"}, {"unitId": None}):
                with self.subTest(change=change), self.assertRaisesRegex(ValueError, "分间"):
                    evidence.check_room_bookings(Path("."), [first, {**other, **change}])

    def test_nested_creator_table_overflow_is_rejected(self):
        row = {"role": "creator", "page": "posts", "width": 320, "brokenImages": 0, "colorScheme": "light",
               "resizeError": False, "outside": [], "alerts": 0, "hasMainContent": True, "documentOverflow": 0,
               "mainOverflow": 0, "creatorTableOverflow": 376}
        data = {"issues": [], "colorScheme": "light", "output": [row]}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png"):
            with self.assertRaisesRegex(ValueError, "记录容器越界"):
                evidence.views(Path("."), {320}, 1, "light")
            row["creatorTableOverflow"] = 0
            evidence.views(Path("."), {320}, 1, "light")

    def test_third_version_requires_both_drawer_counts(self):
        step = {"name": "user-live-views-and-journeys", "light": 250, "dark": 50, "redirects": 14,
                "booking": 64, "community": 13, "lightDrawers": 10, "darkDrawers": 2}
        trace = "".join(f"USER_LIVE {key} {value} issues 0\n" for key, value in step.items() if key != "name")
        evidence.check_totals(trace, step, version=3)
        for change in (trace.replace("darkDrawers 2", "darkDrawers 1"), trace.replace("lightDrawers", "other"),
                       trace + "USER_LIVE darkDrawers 2 issues 0\n", trace.replace("issues 0", "issues 1")):
            with self.subTest(change=change), self.assertRaises(ValueError):
                evidence.check_totals(change, step, version=3)
        prior = {key: value for key, value in step.items() if not key.endswith("Drawers")}
        old_trace = "".join(line for line in trace.splitlines(True) if "Drawers" not in line)
        evidence.check_totals(old_trace, prior, version=2)
        with self.assertRaises(ValueError):
            evidence.check_totals(old_trace, prior, version=3)
        evidence.check_totals(old_trace.replace("booking 64", "booking 63"), prior | {"booking": 63}, version=2)
        with self.assertRaisesRegex(ValueError, "真实用户流程数量不全"):
            evidence.check_totals(trace.replace("booking 64", "booking 63"), step | {"booking": 63}, version=3)

    def test_default_booking_minute_and_persisted_time(self):
        # 进入表单和完成房源加载可能跨过一分钟。两个边界都允许，错一天或偏移时区必须识别。
        observed = {"opened": 1_800_000_059_990, "loaded": 1_800_000_060_010, "suggested": 1_800_003_600_000,
                    "requested": 1_800_003_600_000}
        orders = {"bookingTime": observed, "statuses": [{"confirmed": "2027-01-15T09:00:00Z"}]}
        evidence.check_booking_time(orders)
        evidence.check_booking_time(orders | {"bookingTime": observed | {"suggested": 1_800_003_660_000}})
        for change in ({"suggested": observed["suggested"] - 86_400_000},
                       {"suggested": observed["suggested"] + 1}, {"opened": observed["loaded"] + 1},
                       {"requested": observed["requested"] + 28_800_000}, {"loaded": None}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                evidence.check_booking_time(orders | {"bookingTime": observed | change})
        with self.assertRaises(ValueError):
            evidence.check_booking_time(orders | {"statuses": []})
        with self.assertRaises(ValueError):
            evidence.check_booking_time({})

    def test_night_booking_views_must_be_read_only_and_use_the_same_day(self):
        values = [{"width": width, "reads": {"property": 200, "availability": 200, "calendar": 200},
                   "suggested": "2027-01-01T00:22", "writes": 0} for width in (1440, 390)]
        with patch.object(evidence, "check_png") as png:
            evidence.check_night_views(Path("."), {"night": values})
            self.assertEqual(png.call_count, 2)
            for change in ({"width": 390}, {"writes": 1}, {"suggested": "2026-12-31T00:22"},
                           {"reads": values[0]["reads"] | {"calendar": 401}}, {"reads": {"property": 200}}):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    evidence.check_night_views(Path("."), {"night": [values[0] | change, values[1]]})
            with self.assertRaises(ValueError):
                evidence.check_night_views(Path("."), {"night": values[:1]})

    def test_third_version_cannot_omit_the_queued_logout(self):
        step = {"name": "session-live-tabs", "passed": 2}
        trace = "".join(f"SESSION_LIVE {client} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\n"
                        for client in ("user", "admin"))
        evidence.check_totals(trace, step, version=2)
        with self.assertRaises(ValueError):
            evidence.check_totals(trace, step, version=3)

    def test_nested_clipping_and_missing_measurements(self):
        row = {"role": "creator", "page": "posts", "width": 320, "brokenImages": 0, "colorScheme": "light",
               "resizeError": False, "outside": [], "alerts": 0, "hasMainContent": True, "documentOverflow": 0,
               "mainOverflow": 0, "creatorTableOverflow": 0, "recordFields": 2, "clippedFields": 0}
        data = {"issues": [], "colorScheme": "light", "output": [row]}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png"):
            evidence.views(Path("."), {320}, 1, "light", version=3)
            for field in ("recordFields", "clippedFields", "creatorTableOverflow"):
                data["output"] = [{k: v for k, v in row.items() if k != field}]
                with self.subTest(missing=field), self.assertRaises(ValueError):
                    evidence.views(Path("."), {320}, 1, "light", version=3)
            for invalid in ({"clippedFields": 1}, {"recordFields": 0}, {"creatorTableOverflow": 1}):
                data["output"] = [row | invalid]
                with self.subTest(change=invalid), self.assertRaises(ValueError):
                    evidence.views(Path("."), {320}, 1, "light", version=3)

    def test_reading_controls_match_pages_and_widths(self):
        base = {"width": 320, "brokenImages": 0, "colorScheme": "light", "resizeError": False,
                "outside": [], "alerts": 0, "hasMainContent": True, "documentOverflow": 0, "mainOverflow": 0,
                "creatorTableOverflow": 0, "recordFields": 0, "clippedFields": 0}
        post = {"kind": "post", "fields": 7, "errors": []}
        notice = {"kind": "notice", "fields": 3, "errors": []}
        rows = [base | {"role": role, "page": page, "controls": check}
                for role, page, check in (("public", "post", post), ("tenant", "business", notice),
                                          ("owner", "ownerPost", post), ("creator", "creatorPost", post))]
        data = {"issues": [], "colorScheme": "light", "output": rows}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png"):
            evidence.views(Path("."), {320}, 4, "light", version=4)
            # 早期的第 4 版记录还没有逐控件测量，保留原有检查。
            historical = [{k: v for k, v in row.items() if k != "controls"} for row in rows]
            data["output"] = historical
            evidence.views(Path("."), {320}, 4, "light", version=4)
            for change in (notice, post | {"fields": 0}, post | {"errors": ["点击受阻"]}, None):
                data["output"] = [rows[0] | {"controls": change}, *rows[1:]]
                with self.subTest(change=change), self.assertRaises(ValueError):
                    evidence.views(Path("."), {320}, 4, "light", version=4)
            for index in range(len(rows)):
                data["output"] = [*rows[:index], historical[index], *rows[index + 1:]]
                with self.subTest(omitted=index), self.assertRaises(ValueError):
                    evidence.views(Path("."), {320}, 4, "light", version=4)
            data["output"] = rows[:3]
            with self.assertRaises(ValueError):
                evidence.views(Path("."), {320}, 3, "light", version=4)

    def test_match_drawers_to_viewport_theme_and_screenshot(self):
        quote = {"role": "owner", "page": "partnerships", "width": 320, "colorScheme": "light",
                 "fields": 14, "clipped": 0, "bodyOverflow": 0, "viewportOverflow": 0, "writes": 0}
        apply = quote | {"role": "creator", "page": "discover"}
        data = {"drawers": [quote, apply]}
        with patch.object(evidence, "read", return_value=data), patch.object(evidence, "check_png") as png:
            evidence.check_drawers(Path("."), {320}, 2, "light")
            self.assertEqual(png.call_count, 2)
            png.assert_any_call(Path("."), "owner-partnerships-drawer-320.png", 320)
            png.assert_any_call(Path("."), "creator-discover-drawer-320.png", 320)
            for bad in ({"clipped": 1}, {"writes": 1}, {"width": 390}, {"colorScheme": "dark"},
                        {"role": "owner"}, {"fields": 0}, {"viewportOverflow": 220}, {"bodyOverflow": 60}):
                data["drawers"] = [quote, apply | bad]
                with self.subTest(change=bad), self.assertRaises(ValueError):
                    evidence.check_drawers(Path("."), {320}, 2, "light")
            for missing in ([quote, quote], [quote], []):
                data["drawers"] = missing
                with self.assertRaises(ValueError):
                    evidence.check_drawers(Path("."), {320}, 2, "light")

    def test_png_size_and_crc(self):
        def chunk(kind, data):
            return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
        png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)) +
               chunk(b"IDAT", zlib.compress(bytes(4))) + chunk(b"IEND", b""))
        with patch.object(Path, "open", return_value=io.BytesIO(png)):
            evidence.check_png(Path("."), "page.png", 1)
        damaged = bytearray(png)
        damaged[-18] ^= 1
        for content, width in ((damaged, 1), (png, 2), (png + b"data", 1), (png[:-2], 1)):
            with self.subTest(width=width), patch.object(Path, "open", return_value=io.BytesIO(content)):
                with self.assertRaises((ValueError, struct.error)):
                    evidence.check_png(Path("."), "page.png", width)


if __name__ == "__main__":
    unittest.main()
