"""只读复核一次 Windows 完整验收的日志、截图和账本，无需重新登录或启动服务。"""
import argparse
import json
import re
import struct
import zlib
from datetime import datetime
from pathlib import Path

LOCAL = Path(__file__).resolve().parents[2] / ".local"
WIDTHS = {320, 390, 768, 1024, 1440}
READING_CONTROLS = {
    "tenant-business": ("notice", 3),
    "public-post": ("post", 7),
    "owner-ownerPost": ("post", 7),
    "creator-creatorPost": ("post", 7),
}
STEPS = {
    "windows-process-isolation", "database-offline", "permit-offline", "backend-package",
    "user-unit", "user-build", "user-mock-edge", "admin-build", "admin-mock-edge",
    "isolated-http-edge", "user-live-views-and-journeys", "admin-live-views", "admin-live-decisions",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def evidence_dirs(log, name, count):
    """只取该轮分项日志写出的目录名，防止选到另一轮或取用日志内的任意文件路径。"""
    content = log.read_text(encoding="utf-8-sig").replace("\\", "/")
    children = re.findall(r"\.local/" + re.escape(name) + r"/([a-zA-Z0-9_-]+)", content)
    require(len(children) == count == len(set(children)), f"{log.name} 的 {name} 证据目录不完整")
    return [LOCAL / name / child for child in children]


def check_png(folder, name, width=None):
    require(re.fullmatch(r"[a-zA-Z0-9_-]+\.png", name), "截图文件名无效")
    path = folder / name
    with path.open("rb") as stream:
        header = stream.read(24)
        require(header.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR"), f"{name} PNG 文件头损坏")
        w, h = struct.unpack(">II", header[16:24])
        require(h > 0 and w > 0 and (width is None or w == width), f"{name} 尺寸异常")
        stream.seek(8)
        image = False
        while True:
            length, tag = struct.unpack(">I4s", stream.read(8))
            require(length <= 64 * 1024 * 1024, f"{name} 数据块超出截图范围")
            chunk = stream.read(length)
            crc, = struct.unpack(">I", stream.read(4))
            require(zlib.crc32(chunk, zlib.crc32(tag)) == crc, f"{name} PNG 数据块损坏")
            image |= tag == b"IDAT"
            if tag == b"IEND":
                require(image and not chunk and not stream.read(1), f"{name} PNG 内容不完整")
                return


def views(folder, widths, expected, theme=None, version=1):
    """按状态逐一核对视口宽度与实际截图文件，不能用重复的视图填足数量。"""
    admin = theme is None
    data = read(folder / ("metrics.json" if admin else "summary.json"))
    records = data["checks" if admin else "output"]
    require(not data["errors" if admin else "issues"], f"{folder.name} 仍有页面错误")
    require(len(records) == expected, f"{folder.name} 视图数与总表不符")
    names = set()
    shots = set()
    booking_counts = set()
    # 早期版本未记录阅读控件。只要有一处记录，就要逐页逐宽度核对。
    check_reading = not admin and any("controls" in record for record in records)
    for item in records:
        width = item["width"]
        require(not item["brokenImages"], "存在缺失的图片")
        if admin:
            name = item["name"]
            require(item["scrollWidth"] <= width and not (item["errors"] or item["overflow"]), name)
            if version >= 4 and name == "bookings":
                stats = item.get("bookings") or {}
                named, count = stats.get("named"), stats.get("records")
                require(type(named) is int and type(count) is int and 0 < named <= count and
                        stats.get("issues") == [], "管理端预约的房间名或编号与响应不符")
                booking_counts.add((count, named))
        else:
            name = item["role"] + "-" + item["page"]
            require(data["colorScheme"] == theme == item["colorScheme"], "主题不一致")
            require(item["hasMainContent"] and not (item["resizeError"] or item["outside"] or item["alerts"]), name)
            require(max(item["documentOverflow"], item["mainOverflow"], item.get("creatorTableOverflow", 0)) <= 1,
                    name + " 页面或创作者记录容器越界")
            if version >= 3:
                require(item.get("creatorTableOverflow") == 0 and item.get("clippedFields") == 0 and
                        isinstance(item.get("recordFields"), int) and item["recordFields"] >= 0,
                        name + " 记录字段裁切或缺少实测值")
                if name in {"owner-desk", "owner-partnerships", "creator-posts", "creator-offers", "creator-discover"}:
                    require(item["recordFields"] > 0, name + " 缺少实际业务记录")
            if check_reading and name in READING_CONTROLS:
                controls = item.get("controls")
                require(isinstance(controls, dict) and controls.get("errors") == [] and
                        (controls.get("kind"), controls.get("fields")) == READING_CONTROLS[name],
                        f"{name} 在 {width} 像素的通知或帖子控件有误")
        names.add(name)
        shots.add((name, width))
        check_png(folder, f"{name}-{width}.png", width)
    require(len(shots) == expected and shots == {(n, w) for n in names for w in widths}, "缺失视口或视图重复")
    if check_reading:
        require(READING_CONTROLS.keys() <= names, "缺少通知或工作台帖子视图")
    if admin and version >= 4:
        require(len(booking_counts) == 1, "管理端各宽度的预约数量不一致或没有预约视图")
    return names, data.get("redirects", [])


def check_room_bookings(folder, rows):
    """同套两个房间要有不同的预约，接单前取消，不产生款项。"""
    require(isinstance(rows, list) and len(rows) == 2, "缺少分间预约")
    for row in rows:
        require(all(type(row.get(key)) is int and row[key] > 0 for key in ("id", "propertyId", "unitId")) and
                row.get("status") == "CANCELLED" and row.get("payment") == "NONE", "分间编号或取消记录异常")
    require(rows[0]["propertyId"] == rows[1]["propertyId"] and rows[0]["id"] != rows[1]["id"] and
            rows[0]["unitId"] != rows[1]["unitId"], "分间预约必须是同套不同房间")
    for width in (320, 390):
        check_png(folder, f"rooms-{width}.png", width)


def check_drawers(folder, widths, expected, theme):
    """每个主题、角色、宽度各有一张抽屉截图，检查视口、内部字段和只读约束。"""
    records = read(folder / "summary.json").get("drawers", [])
    pairs = {("owner", "partnerships"), ("creator", "discover")}
    required = {(role, page, width) for role, page in pairs for width in widths}
    actual = {(item["role"], item["page"], item["width"]) for item in records}
    require(actual == required and len(records) == len(required) == expected, "合作抽屉缺失或重复")
    for item in records:
        require(item.get("colorScheme") == theme, "合作抽屉主题不一致")
        require(item.get("fields", 0) >= 10 and all(item.get(key) == 0 for key in
                ("clipped", "viewportOverflow", "bodyOverflow", "writes")), "抽屉字段、可见范围或只读检查异常")
        check_png(folder, f'{item["role"]}-{item["page"]}-drawer-{item["width"]}.png', item["width"])


def check_trace(log, run, data):
    """按本次 JVM 记录的场次、阶段和检查点逐个比对浏览器，拒绝混入其他轮次。"""
    for label, expected in (("RUN", [run]), ("STEP", data["steps"]), ("CHECK", data["checkpoints"])):
        actual = re.findall(r"^CROSS_ROLE " + label + r" (.+)$", log, re.MULTILINE)
        require(actual == expected, f"四角色 {label} 与本次 Java 日志不符")
    total = f'{len(data["steps"])} steps {data["apiResponses"]} API responses 0 errors'
    require(re.findall(r"^CROSS_ROLE FINISHED (.+)$", log, re.MULTILINE) == [total], "四角色日志总数不符")


def check_totals(log, step, version=1):
    """用各工具的原始结束标记核对摘要，拒绝缺尾、重复或与摘要不一致的统计。"""
    name = step["name"]
    if "-live-" in name:
        require(not re.search(r"\b(?:ws|http) proxy(?: socket)? error:", log, re.I),
                name + " 本地代理报错")
    if name in ("backend-package", "isolated-http-edge"):
        totals = re.findall(r"Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)[ \t]*$", log, re.M)
        expected = tuple(str(step[k]) for k in ("tests", "failures", "errors", "skipped"))
        require(totals == [expected] and step["tests"] > 0 and "BUILD SUCCESS" in log, name + " Maven 统计不符")
    elif name.endswith("-offline"):
        require(re.findall(r"^Ran (\d+) tests?", log, re.M) == [str(step["tests"])] and
                re.search(r"^OK[ \t]*$", log, re.M), name + " 离线统计不符")
    elif name == "user-unit":
        count = str(step["passed"])
        require(re.findall(r"^\s*Tests\s+(\d+) passed\s+\((\d+)\)", log, re.M) == [(count, count)], "单测统计不符")
    elif name.endswith("-mock-edge"):
        require(re.findall(r"^\s*(\d+) passed \(", log, re.M) == [str(step["passed"])] and
                not re.search(r"^\s*\d+ (failed|flaky|skipped)\b", log, re.M), name + " 模拟界面统计不符")
    elif name.endswith("-build"):
        require("built in " in log, name + " 无构建结束标记")
    elif name == "user-live-views-and-journeys":
        actual = re.findall(r"^USER_LIVE (\w+) (\d+) issues 0[ \t]*$", log, re.M)
        metrics = ("light", "dark", "redirects", "booking", "community")
        require(step["booking"] >= {1: 58, 2: 63, 3: 64, 4: 64}[version] and step["community"] >= 13,
                "真实用户流程数量不全")
        if version >= 3:
            require(step.get("lightDrawers") == 2 * len(WIDTHS) and step.get("darkDrawers") == 2,
                    "未完整核对两种主题的合作抽屉")
            metrics += ("lightDrawers", "darkDrawers")
        require(sorted(actual) == sorted((key, str(step[key])) for key in metrics), "真实用户端统计不符")
    elif name == "admin-live-views":
        require(f' checks {step["views"]} issues 0' in log, "管理端视图统计不符")
    elif name == "admin-live-decisions":
        require(f' {step["checks"]} checks 0 errors PASS' in log, "管理端操作统计不符")
        if version >= 4:
            label = "ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390"
            require(step["checks"] >= 30 and step.get("roomBookings") == 2 and
                    [line for line in log.splitlines() if line.startswith("ADMIN_ROOMS ")] == [label],
                    "分间预约操作记录不完整")
    elif name == "session-live-tabs":
        clients = re.findall(r"^SESSION_LIVE (user|admin) logout 200 previous 401 current 200 "
                             r"preserved cleaned 401 issues 0[ \t]*$", log, re.M)
        require(step["passed"] == 2 and sorted(clients) == ["admin", "user"] and "SESSION_ERROR" not in log,
                "跨标签退出的两端结果不完整")
        # 早期两端只检查真实退出回执迟到。新增排队场景后，摘要与原始日志必须同时存在。
        if version >= 3 or "queued" in step or "SESSION_QUEUE" in log:
            queued = re.findall(r"^SESSION_QUEUE (user|admin) requests 0 previous 200 current 200 "
                                r"preserved cleaned 401 issues 0[ \t]*$", log, re.M)
            require(step.get("queued") == 2 and sorted(queued) == ["admin", "user"],
                    "跨标签排队退出结果不完整")
        if version >= 4 or "sockets" in step or "loggedOut" in step or "SESSION_SOCKET" in log or "SESSION_CLOSE" in log:
            final = re.findall(r"^SESSION_CLOSE (user|admin) logout 200 previous 200 current 401 "
                               r"tabs 2 issues 0[ \t]*$", log, re.M)
            require(step.get("loggedOut") == 2 and sorted(final) == ["admin", "user"],
                    "主动退出时未核对两个标签和同一账号的不同登录")
            socket = "SESSION_SOCKET user opened 6 authenticated 6 closed 6 issues 0"
            require(step.get("sockets") == 6 and
                    [line.rstrip() for line in log.splitlines() if line.startswith("SESSION_SOCKET ")] == [socket],
                    "用户端咨询连接、认证或关闭结果不完整")


def check_booking_time(orders):
    """按实际打开和加载时间复算默认分钟，核对改填后的北京时间与首条服务端回执。"""
    timing = orders.get("bookingTime")
    required = ("opened", "loaded", "suggested", "requested")
    require(isinstance(timing, dict) and all(type(timing.get(key)) is int for key in required), "预约时间证据缺失")
    opened, loaded, suggested, requested = (timing[key] for key in required)
    minute = 60_000
    require(0 < opened <= loaded and suggested % minute == 0 and
            opened // minute <= suggested // minute - 60 <= loaded // minute and
            15 * minute <= suggested - loaded <= 60 * 86_400_000, "默认看房时间不在打开表单后一小时的有效分钟内")
    statuses = orders.get("statuses")
    require(isinstance(statuses, list) and statuses and isinstance(statuses[0], dict) and
            isinstance(statuses[0].get("confirmed"), str), "缺少首笔预约回执")
    confirmed = datetime.fromisoformat(statuses[0]["confirmed"])
    require(confirmed.tzinfo is not None and requested % minute == 0 and
            confirmed.timestamp() * 1000 == requested, "首次预约回执与页面提交的北京时间不一致")


def check_night_views(folder, orders):
    """跨年页面需读取隔离服务的真实日历和单元状态，两个视口均不得写入预约。"""
    rows = orders.get("night")
    require(isinstance(rows, list) and len(rows) == 2 and all(isinstance(row, dict) for row in rows)
            and {row.get("width") for row in rows} == {1440, 390}, "跨年预约视口不全")
    for row in rows:
        width = row["width"]
        require(row.get("reads") == {"property": 200, "availability": 200, "calendar": 200} and
                row.get("writes") == 0 and row.get("suggested") == "2027-01-01T00:22", "跨年预约读取或默认时间不符")
        check_png(folder, f"night-booking-{width}.png", width)


def cross_role(step):
    """核对同一场四角色流程、数据库检查点和各方账本余额。"""
    result = re.fullmatch(r"\.local/it-browser/(cross-role-[0-9a-f-]{36})", step["crossRoleEvidence"])
    require(result is not None, "四角色证据路径无效")
    folder = LOCAL / "it-browser" / result[1]
    data = read(folder / "summary.json")
    require(data["passed"] and not data["failures"], "四角色流程失败")
    require(len(data["steps"]) == step["crossRoleSteps"] >= 35, "四角色流程阶段数异常")
    require(data["apiResponses"] == step["crossRoleResponses"] > 0, "四角色响应数不符")
    require(len(data["checkpoints"]) == step["crossRoleCheckpoints"] >= 11, "四角色检查点数量不符")
    require({"accepted", "paid", "arrived", "disputed", "settle", "complete"} <= set(data["checkpoints"]),
            "缺少付款、到场、异议或核账记录")
    for role, balance in (("owner", 48000), ("creator", 101388)):
        wallet = data[role]
        require(wallet["availableFen"] == wallet["ledgerAvailableFen"] == balance, role + " 余额不符")
        require(wallet["frozenFen"] == wallet["ledgerFrozenFen"] == 0, role + " 冻结款不符")
        require(wallet["unbalancedTransactions"] == wallet["globalAccountNetFen"] == 0, "账本未平衡")
    require(len(data["screenshots"]) == len(set(data["screenshots"])) >= 15, "四角色截图不完整或重复")
    for name in data["screenshots"]:
        check_png(folder, name)
    return folder, data


def verify(run_id):
    """只认可启用了数据库、浏览器和真实联调的完成轮次，不退回旧的成功结果。"""
    require(re.fullmatch(r"\d{8}-\d{6}-\d{3}", run_id), "请指定完整运行编号")
    run = LOCAL / "windows-dev" / ("verify-" + run_id)
    summary = read(run / "summary.json")
    require(summary.get("run") == run_id and summary.get("stage") == "All" and
            all(summary.get(k) is True for k in ("database", "browser", "live", "completed")), "未完成整组验收")
    steps = {step["name"]: step for step in summary["steps"]}
    version = summary.get("formatVersion", 1)
    require(version in (1, 2, 3, 4), "无法识别的验收记录版本")
    required = STEPS | ({"session-live-tabs"} if version >= 2 else set())
    require(required <= steps.keys() and len(steps) == len(summary["steps"]), "缺少分项或分项重复")
    for name, step in steps.items():
        require(re.fullmatch(r"[a-z-]+", name) and step["verified"] is True and step["exitCode"] == 0, f"{name} 未通过")
        require(step["log"] == name + ".log", f"{name} 日志名不符")
        content = (run / step["log"]).read_text(encoding="utf-8-sig")
        require(content.strip(), f"{name} 日志为空")
        check_totals(content, step, version)
        if name in ("backend-package", "isolated-http-edge"):
            require(step["errors"] == step["failures"] == 0 and step["tests"] == step["passed"] + step["skipped"], name)
            require(step["skipped"] == 0 or (name == "backend-package" and step["skipped"] == 1 and
                    step["skippedClasses"] == ["LocalFileStorageTest"]), "存在未解释的跳过项")

    customer = steps["user-live-views-and-journeys"]
    log = run / "user-live-views-and-journeys.log"
    light, dark = evidence_dirs(log, "user-live", 2)
    booking, social = evidence_dirs(log, "user-journey", 2)
    admin, = evidence_dirs(run / "admin-live-views.log", "admin-live", 1)
    actions, = evidence_dirs(run / "admin-live-decisions.log", "admin-actions", 1)
    first, redirects = views(light, WIDTHS, customer["light"], "light", version)
    second, _ = views(dark, {390}, customer["dark"], "dark", version)
    require(first == second and len(first) >= 50, "亮色和暗色状态未对齐")
    require(len(redirects) == customer["redirects"] >= 14, "跳转记录不全")
    admin_names, _ = views(admin, WIDTHS, steps["admin-live-views"]["views"], version=version)
    require(len(admin_names) >= 20, "缺少管理端状态")
    check_png(light, "creator-current-cooperation.png")
    check_png(admin, "menu-320.png", 320)

    orders = read(booking / "summary.json")
    community = read(social / "summary.json")
    for name, data in (("booking", orders), ("community", community)):
        require(data["passed"] and not data["failures"] and len(data["checks"]) == customer[name], name)
    if version >= 3:
        check_booking_time(orders)
    money = orders["wallets"]
    require(money["before"] == money["afterCancellation"], "退款后房东余额未恢复")
    require(money["before"]["availableFen"] - money["afterAccept"]["availableFen"] == 2000 and
            money["afterAccept"]["frozenFen"] - money["before"]["frozenFen"] == 2000, "到场预算变化不符")
    require(sorted((row["kind"], row["amountFen"]) for row in orders["deposits"]) ==
            [("PAY", 5000), ("REFUND", 5000)], "预约款流水不符")
    require(len({row["bookingId"] for row in orders["deposits"]}) == 1, "退款与原付款不属于同一订单")
    require(community["socketEvents"]["sent"] > 0 and community["socketEvents"]["received"] > 0, "会话未双向收发")
    decisions = read(actions / "summary.json")
    require(decisions["complete"] and not decisions["errors"] and len(decisions["checks"]) ==
            steps["admin-live-decisions"]["checks"] >= 25, "管理操作记录不符")
    extra_shots = 2  # 合作详情和管理端窄屏菜单
    if version >= 4:
        check_room_bookings(actions, decisions.get("roomBookings"))
        extra_shots += 2
    if version >= 3:
        check_drawers(light, WIDTHS, customer["lightDrawers"], "light")
        check_drawers(dark, {390}, customer["darkDrawers"], "dark")
        check_night_views(booking, orders)
        extra_shots += customer["lightDrawers"] + customer["darkDrawers"] + 2
    for folder, files in [(booking, ["create-booking", "change-time", "check-change", "deposits", "support"]),
                          (social, ["messages", "reactions", "shared-card"]),
                          (actions, ["hidden", "closed", "case-receipt"])]:
        for file in files:
            check_png(folder, file + ".png")
            extra_shots += 1
    for width in WIDTHS:
        check_png(booking, f"refunded-notice-{width}.png", width)
        extra_shots += 1
    cross, scenario = cross_role(steps["isolated-http-edge"])
    check_trace((run / "isolated-http-edge.log").read_text(encoding="utf-8-sig"),
                cross.name.removeprefix("cross-role-"), scenario)
    shots = len(scenario["screenshots"])
    folders = [cross, light, dark, booking, social, admin, actions]
    total = customer["light"] + customer["dark"] + steps["admin-live-views"]["views"] + shots + extra_shots
    print(f"{run_id} 验收记录一致，{len(steps)} 步，已核对 {total} 张截图。")
    for folder in folders:
        print(folder.relative_to(LOCAL.parent).as_posix())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", help="完整验收 summary.json 中的 run 编号")
    try:
        verify(parser.parse_args().run)
    except (ValueError, OSError, KeyError, TypeError, struct.error) as problem:
        raise SystemExit(f"证据核对失败。{problem}") from None
