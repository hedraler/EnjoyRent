"""Generate ER documentation from the repository DDL, without connecting to MySQL.

Run from any directory with Python 3 and matplotlib installed.
"""

from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent
NAMES = {
    "app_user": "用户账号", "user_role": "用户角色", "user_profile": "用户资料",
    "creator_profile": "创作者资料", "verified_owner": "认证房东身份",
    "owner_profile": "房东账号档案", "owner_application": "房东认证申请",
    "file_object": "文件元数据", "review_event": "审核记录",
    "rental_property": "房源", "rental_unit": "出租单元", "property_revision": "房源版本快照",
    "cooperation": "推广合作", "community_post": "社区帖子", "promotion_touch": "推广触点",
    "booking": "看房预约", "booking_payment": "预约付款",
    "deposit_transaction": "预约款流水", "deposit_entry": "预约款资金流向",
    "attendance_window": "到场计奖窗口", "booking_outbox": "预约延时消息发件箱",
    "lease_intent": "租赁意向", "reward_claim": "推广奖励", "reward_reversal": "奖励冲正",
    "wallet_account": "推广钱包账户", "wallet_transaction": "钱包流水",
    "wallet_entry": "钱包分录", "wallet_reservation": "奖励资金预留",
    "operation_event": "业务操作事件", "notification": "通知", "conversation": "咨询会话",
    "consultation_message": "咨询留言", "post_favorite": "帖子收藏", "support_case": "运营申诉",
    "lease_contract": "租赁合同", "rent_bill": "租金账单", "rent_payment": "租金付款",
    "post_region": "帖子地区", "user_post_view": "帖子浏览", "user_property_view": "房源浏览",
    "property_post_comment": "房源评论", "property_comment_reply": "评论回复关系",
    "property_post_like": "房源点赞", "property_post_favorite": "房源收藏",
    "user_follow": "用户关注", "social_notification": "互动通知",
}
GROUPS = {
    "用户、身份与文件": list(NAMES)[:9],
    "房源与出租单元": ["rental_property", "rental_unit", "property_revision"],
    "推广与社区": ["cooperation", "community_post", "promotion_touch", "post_region", "user_post_view", "user_property_view", "property_post_comment", "property_comment_reply", "property_post_like", "property_post_favorite"],
    "预约与预约款": ["booking", "booking_payment", "deposit_transaction", "deposit_entry", "attendance_window", "booking_outbox"],
    "租赁意向与奖励": ["lease_intent", "reward_claim", "reward_reversal", "lease_contract", "rent_bill", "rent_payment"],
    "推广钱包": ["wallet_account", "wallet_transaction", "wallet_entry", "wallet_reservation"],
    "通知、咨询与运营": ["operation_event", "notification", "conversation", "consultation_message", "post_favorite", "support_case", "user_follow", "social_notification"],
}


def split_sql(value):
    """Split top-level SQL lists, respecting strings and nested expressions."""
    parts, start, depth, quote, i = [], 0, 0, None, 0
    while i < len(value):
        char = value[i]
        if quote:
            if char == "\\":
                i += 2
                continue
            if char == quote:
                if i + 1 < len(value) and value[i + 1] == quote:
                    i += 2
                    continue
                quote = None
        elif char in "'\"`":
            quote = char
        elif char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        elif char == "," and depth == 0:
            parts.append(value[start:i].strip())
            start = i + 1
        i += 1
    return parts + [value[start:].strip()]


def read_schema():
    tables = {}
    for path in sorted((ROOT / "infra/sql").glob("create_*.sql")):
        sql = re.sub(r"--[^\n]*", "", path.read_text(encoding="utf-8"))
        for match in re.finditer(r"CREATE TABLE (\w+)\s*\((.*?)\)\s*ENGINE", sql, re.S | re.I):
            name, body = match.groups()
            table = {"columns": {}, "pk": [], "unique": [], "fk": [], "source": path.name}
            for statement in split_sql(body):
                fk = re.search(r"FOREIGN KEY\s*\(([^)]+)\)\s*REFERENCES\s+(\w+)\s*\(([^)]+)\)", statement, re.I)
                if fk:
                    cols, parent, refs = fk.groups()
                    table["fk"].append(([c.strip() for c in cols.split(",")], parent, [c.strip() for c in refs.split(",")]))
                    continue
                pk = re.match(r"PRIMARY KEY\s*\(([^)]+)\)", statement, re.I)
                if pk:
                    table["pk"] = [c.strip() for c in pk[1].split(",")]
                    continue
                unique = re.match(r"UNIQUE KEY\s+\w+\s*\(([^)]+)\)", statement, re.I)
                if unique:
                    table["unique"].append([c.strip() for c in unique[1].split(",")])
                    continue
                if re.match(r"(?:CONSTRAINT|CHECK|KEY)\b", statement, re.I):
                    continue
                column = re.match(r"(\w+)\s+(\w+(?:\([\d,]+\))?)(.*)", statement, re.S)
                if not column:
                    raise ValueError(f"Unrecognized column: {name}: {statement}")
                col, dtype, tail = column.groups()
                values = re.findall(r"'([^']*)'", tail.split(")", 1)[0]) if dtype.lower() == "enum" else []
                table["columns"][col] = {"type": dtype.lower(), "nullable": "NOT NULL" not in tail.upper() and "PRIMARY KEY" not in tail.upper(), "generated": "GENERATED ALWAYS" in tail.upper(), "values": values}
                if "PRIMARY KEY" in tail.upper():
                    table["pk"].append(col)
            for col in table["pk"]:
                table["columns"][col]["nullable"] = False
            tables[name] = table
    extension = (ROOT / "infra/sql/extend_wallet_for_rewards.sql").read_text(encoding="utf-8")
    assert re.search(r"ALTER TABLE wallet_reservation ADD settlement_key VARCHAR\(96\) NULL", extension)
    tables["wallet_reservation"]["columns"]["settlement_key"] = {"type": "varchar(96)", "nullable": True, "generated": False}
    assert set(tables) == set(NAMES)
    assert sorted(t for group in GROUPS.values() for t in group) == sorted(tables)
    for name, table in tables.items():
        assert table["pk"], name
        for cols, parent, refs in table["fk"]:
            assert set(cols) <= table["columns"].keys(), (name, cols)
            assert set(refs) <= tables[parent]["columns"].keys(), (parent, refs)
    return tables


def mermaid(tables, members, external=False):
    selected = set(members)
    if external:
        selected.update(parent for name in members for _, parent, _ in tables[name]["fk"])
    lines = ["erDiagram"]
    for name in sorted(selected):
        table = tables[name]
        lines.extend([f"    %% {NAMES[name]}", f"    {name} {{"])
        foreign = {col for cols, _, _ in table["fk"] for col in cols}
        for col, info in table["columns"].items():
            if name not in members and col not in table["pk"]:
                continue
            keys = []
            if col in table["pk"]:
                keys.append("PK")
            if col in foreign:
                keys.append("FK")
            if [col] in table["unique"]:
                keys.append("UK")
            flags = ["可空" if info["nullable"] else "必填"]
            if info["generated"]:
                flags.append("生成列")
            if info.get("values"):
                flags.append("取值 " + "/".join(info["values"]))
            dtype = info["type"].replace(",", "_")
            lines.append(f'        {dtype} {col}' + (" " + ",".join(keys) if keys else "") + f' "{" / ".join(flags)}"')
        lines.append("    }")
    for child in members:
        table = tables[child]
        for cols, parent, _ in table["fk"]:
            optional = any(table["columns"][col]["nullable"] for col in cols)
            unique = any(set(key) <= set(cols) for key in [table["pk"]] + table["unique"])
            left = "|o" if optional else "||"
            right = "o|" if unique else "o{"
            line = "--" if set(cols) <= set(table["pk"]) else ".."
            lines.append(f'    {parent} {left}{line}{right} {child} : "{",".join(cols)}"')
    return "\n".join(lines) + "\n"


def draw_overview():
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.patches import FancyBboxPatch, FancyArrowPatch
    from matplotlib.font_manager import FontProperties

    font = FontProperties(fname="C:/Windows/Fonts/msyh.ttc")
    plt.rcParams["svg.fonttype"] = "none"
    fig, ax = plt.subplots(figsize=(16, 20), dpi=160)
    fig.patch.set_facecolor("#f5f7fb")
    ax.set(xlim=(0, 1600), ylim=(2020, 0))
    ax.axis("off")
    fig.subplots_adjust(left=0.015, right=0.985, top=0.99, bottom=0.01)
    ax.text(45, 55, "享租客 · 后端核心 ER 图", fontproperties=font, fontsize=26, color="#13243a", weight="bold")
    ax.text(45, 94, "依据仓库 SQL｜核心表与主要外键｜完整 34 张表见 er-diagram.md", fontproperties=font, fontsize=12, color="#53657a")
    ax.text(45, 126, "连线两端标示基数；N = 多条；0..1 = 可选单条。此图省略次要字段与部分跨模块外键。", fontproperties=font, fontsize=10, color="#53657a")
    positions = {
        "app_user": (45, 180), "rental_property": (595, 180), "property_revision": (1145, 180),
        "verified_owner": (45, 540), "rental_unit": (595, 540), "cooperation": (1145, 540),
        "booking_payment": (45, 900), "booking": (595, 900), "community_post": (1145, 900),
        "deposit_transaction": (45, 1260), "lease_intent": (595, 1260), "reward_claim": (1145, 1260),
        "deposit_entry": (45, 1620), "wallet_reservation": (595, 1620), "wallet_account": (1145, 1620),
    }
    fields = {
        "app_user": ["PK  id", "UK  username"],
        "rental_property": ["PK  id", "FK  owner_user_id", "FK  verified_owner_id"],
        "property_revision": ["PK  id", "FK  property_id", "JSON  snapshot_json"],
        "verified_owner": ["PK  id", "UK  identity_hash"],
        "rental_unit": ["PK  id", "FK  property_id", "unit_code"],
        "cooperation": ["PK  id", "FK  unit_id", "FK  creator_user_id"],
        "booking_payment": ["PK/FK  booking_id", "amount_fen", "status"],
        "booking": ["PK  id", "FK  unit_id / property_id", "FK  tenant_user_id"],
        "community_post": ["PK  id", "FK  author_user_id", "FK  cooperation_id (可空)"],
        "deposit_transaction": ["PK  id", "FK  booking_id", "kind / amount_fen"],
        "lease_intent": ["PK  id", "FK  booking_id / unit_id", "FK  deal_reservation_id (可空)"],
        "reward_claim": ["PK  id", "FK  booking_id / intent_id", "FK/UK  reservation_id"],
        "deposit_entry": ["FK/UK  transaction_id", "from_id / to_id", "ENUM kind / amount_fen = 5000"],
        "wallet_reservation": ["PK  id", "FK  account_id", "purpose / amount_fen"],
        "wallet_account": ["PK  id", "FK/UK  owner_user_id (可空)", "available_fen / frozen_fen"],
    }
    width, height = 400, 218

    def anchor(name, side):
        x, y = positions[name]
        return {"L": (x, y + height / 2), "R": (x + width, y + height / 2), "T": (x + width / 2, y), "B": (x + width / 2, y + height)}[side]

    def edge(parent, child, start, end, parent_card="1", child_card="N", curve=0):
        a, b = anchor(parent, start), anchor(child, end)
        ax.add_patch(FancyArrowPatch(a, b, arrowstyle="-", connectionstyle=f"arc3,rad={curve}", color="#71849b", linewidth=1.6, zorder=1))
        for point, other, label in [(a, b, parent_card), (b, a, child_card)]:
            dx, dy = other[0] - point[0], other[1] - point[1]
            length = (dx * dx + dy * dy) ** 0.5
            px, py = point[0] + dx / length * 35, point[1] + dy / length * 35
            ax.text(px, py, label, ha="center", va="center", fontsize=10, color="#264f7b", backgroundcolor="#f5f7fb", zorder=4)

    edge("app_user", "rental_property", "R", "L")
    edge("verified_owner", "rental_property", "R", "L")
    edge("rental_property", "property_revision", "R", "L")
    edge("rental_property", "rental_unit", "B", "T")
    edge("rental_unit", "cooperation", "R", "L")
    edge("rental_unit", "booking", "B", "T")
    edge("cooperation", "community_post", "B", "T", "0..1")
    edge("booking", "booking_payment", "L", "R", child_card="0..1")
    edge("booking", "deposit_transaction", "L", "R")
    edge("deposit_transaction", "deposit_entry", "B", "T", child_card="0..1")
    edge("booking", "lease_intent", "B", "T")
    edge("lease_intent", "reward_claim", "R", "L", "0..1")
    edge("wallet_reservation", "lease_intent", "T", "B", "0..1")
    edge("wallet_reservation", "reward_claim", "R", "L", child_card="0..1")
    edge("wallet_account", "wallet_reservation", "L", "R")
    for name, (x, y) in positions.items():
        color = "#16776d" if name.startswith("wallet") or name == "reward_claim" else "#235a91"
        ax.add_patch(FancyBboxPatch((x, y), width, height, boxstyle="round,pad=0,rounding_size=12", facecolor="white", edgecolor="#cad5e1", linewidth=1.1, zorder=2))
        ax.add_patch(FancyBboxPatch((x, y), width, 76, boxstyle="round,pad=0,rounding_size=12", facecolor=color, edgecolor=color, zorder=2))
        ax.text(x + 17, y + 29, NAMES[name], fontproperties=font, fontsize=13, color="white", zorder=3)
        ax.text(x + 17, y + 58, name, fontsize=10, color="white", zorder=3)
        for i, field in enumerate(fields[name]):
            ax.text(x + 17, y + 108 + 34 * i, field, fontproperties=font, fontsize=10.5, color="#253c54", zorder=3)
    ax.text(45, 1920, "阅读提示", fontproperties=font, fontsize=14, color="#13243a")
    ax.text(45, 1955, "预约款和推广钱包分别记账；房源详情保存在版本快照 JSON；本图基数按 DDL 约束标示。", fontproperties=font, fontsize=11, color="#53657a")
    ax.text(45, 1986, "例如：booking_id 在 lease_intent 中没有唯一键，数据库层面的预约 → 意向是 1:N。", fontproperties=font, fontsize=10, color="#53657a")
    fig.savefig(OUT / "backend-er-overview.png", facecolor=fig.get_facecolor())
    fig.savefig(OUT / "backend-er-overview.svg", facecolor=fig.get_facecolor())
    plt.close(fig)


def main():
    OUT.mkdir(exist_ok=True)
    tables = read_schema()
    full = mermaid(tables, list(tables))
    (OUT / "backend-er.mmd").write_text(full, encoding="utf-8")
    foreign_count = sum(len(t["fk"]) for t in tables.values())
    column_count = sum(len(t["columns"]) for t in tables.values())
    text = ["# 享租客后端 ER 图", "", f"依据仓库 `infra/sql` 的建表脚本及 `extend_wallet_for_rewards.sql` 整理，包含 **{len(tables)} 张表、{column_count} 个字段、{foreign_count} 条数据库外键**。这是源码定义的结构，未连接运行中的数据库。", "", "![核心 ER 图](diagrams/backend-er-overview.png)", "", "[矢量总览](diagrams/backend-er-overview.svg) · [完整 Mermaid 源文件](diagrams/backend-er.mmd)", "", "## 图例与口径", "", "- `PK` 为主键，`FK` 为数据库外键，`UK` 为单字段唯一键；联合唯一键另列。", "- `||` 表示恰好一个，`o|`（左侧写作 `|o`）表示零或一个，`o{` 表示零到多个。", "- Mermaid 实线表示外键参与子表主键的标识关系，虚线表示非标识关系；两者均为真实数据库外键。", "- 子表外键可空时，父表端标记为零或一个。基数按 DDL 中主键、唯一键和可空性确定，不把服务层规则当成数据库唯一约束。", "- 分图完整展示本模块表的字段，跨模块父表只展示主键；每条外键归入其子表所在分图。", "- 金额以整数分存储；`wallet_reservation.settlement_key` 已包含奖励结算扩展。", "", "## 实体目录", "", "| 模块 | 数据表 | 中文含义 |", "| --- | --- | --- |"]
    for group, members in GROUPS.items():
        for name in members:
            text.append(f"| {group} | `{name}` | {NAMES[name]} |")
    for index, (group, members) in enumerate(GROUPS.items(), 1):
        text.extend(["", f"## {index}. {group}", "", "```mermaid", mermaid(tables, members, external=True).rstrip(), "```", "", "联合唯一约束：", ""])
        unique = [f"- `{name}({', '.join(cols)})`" for name in members for cols in tables[name]["unique"] if len(cols) > 1]
        text.extend(unique or ["无额外联合唯一键；复合主键见图中 PK 标记。"])
    text.extend(["", "## 不属于数据库外键的业务引用", "", "这些字段由业务代码解析或校验，不能当成数据库已建立的外键。", "", "| 引用位置 | 关联对象与含义 |", "| --- | --- |", "| `owner_application.identity_file_ids_json` | 指向 `file_object` 的认证材料 ID 列表 |", "| `property_revision.snapshot_json` | 保存房源标题、地址、描述、出租单元详情，以及产权文件和图片 ID；通过 `input.ownershipFileId`、`input.photoFileIds` 引用文件 |", "| `rental_property.revision_number` | 与房源 ID 一起由代码定位当前 `property_revision`，没有复合外键 |", "| `community_post.photo_ids_json` | 指向 `file_object` 的帖子图片 ID 列表 |", "| `lease_intent.owner_evidence_json / tenant_evidence_json`、`support_case.evidence_json` | 指向 `file_object` 的证据文件 ID 列表 |", "| `booking.property_snapshot_json` | 预约创建时保存的房源版本内容 |", "| `booking.source_json / lease_intent.source_json` | 推广归因快照，含触点、帖子、合作、创作者及奖励报价 |", "| `review_event.subject_type + subject_id` | `OWNER` 指向 `owner_application`，`PROPERTY` 指向 `rental_property`；版本号另存于 `revision_number` |", "| `operation_event / notification` 的 `subject_type + subject_id` | 多态业务对象引用 |", "| `conversation.context_type + context_id` | 指向房源（`PROPERTY`）或帖子（`POST`） |", "| `support_case.subject_type + subject_id` | 指向帖子、预约、租赁意向或奖励 |", "| `wallet_transaction.business_type + business_key`、`wallet_reservation.business_key / settlement_key` | 业务关联键或结算键，未定义数据库外键 |", "| `deposit_entry.from_id / to_id` | 用户ID的十进制字符串或固定平台标识 `PLATFORM_ESCROW`；由服务端依据预约确定，未建立用户外键 |", "", "## 容易误读的关系", "", "- `user_role` 以 `(user_id, role)` 为复合主键，角色是枚举值，当前没有独立的角色表。", "- 一个账号最多一条房东档案；同一 `verified_owner` 可对应多个账号档案，`owner_profile.verified_owner_id` 没有唯一键。", "- 一个用户最多一个用户钱包；系统清算账户和平台服务费账户的 `owner_user_id` 为空。", "- `booking_payment`、`booking_outbox` 分别与预约为 1:0..1；`reward_reversal` 与奖励为 1:0..1。", "- `lease_intent.booking_id` 没有唯一键，所以预约与意向在数据库层面是 1:N；`active_unit` 的生成列唯一键限制的是每个出租单元的有效意向。", "- 预约的 `arrival_reservation_id` 和意向的 `deal_reservation_id` 没有唯一键；奖励的 `reservation_id` 有唯一键，因此一条资金预留最多关联一条奖励。", "- `attendance_window` 以 `(tenant_user_id, verified_owner_id)` 为主键，同一租客与认证房东身份组合最多一条窗口记录。", "- 预约款使用 `booking_payment / deposit_transaction / deposit_entry` 独立记账，每笔流水最多对应一条资金流向记录；两表 `kind` 为相同的 MySQL ENUM，联合外键约束 `(transaction_id, kind)`。支付为租客到平台；退款为平台到租客；抵租和补偿为平台到房东。旧分录归档表不属于新库建表结构，迁移见 `runbook.md`。推广资金仍使用钱包双分录。", "", "## 结构来源", ""])
    for source in sorted({table["source"] for table in tables.values()} | {"extend_wallet_for_rewards.sql"}):
        text.append(f"- [{source}](../infra/sql/{source})")
    text.extend(["", "重新生成：`python docs/diagrams/generate_er.py`（绘制 PNG/SVG 需安装 matplotlib，并可访问 Windows 微软雅黑字体）。", ""])
    (ROOT / "docs/er-diagram.md").write_text("\n".join(text), encoding="utf-8")
    draw_overview()
    print(f"Generated: {len(tables)} tables, {column_count} columns, {foreign_count} foreign keys; 7 module diagrams.")


if __name__ == "__main__":
    main()
