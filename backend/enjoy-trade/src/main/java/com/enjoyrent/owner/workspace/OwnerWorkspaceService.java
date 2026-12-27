package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.*;
import java.util.ArrayList;
import java.util.List;

import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Workspace.*;
import com.enjoyrent.booking.service.TradeDirectory;
import tools.jackson.databind.JsonNode;

/** 汇总本人概览。远程只读取三份有界摘要，预约及账单只读本地交易库。 */
@Service
@RequiredArgsConstructor
public class OwnerWorkspaceService {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final TradeDirectory directory;
    private final WorkspaceReads reads;
    @Value("${ms.workspace.snapshot:false}")
    private boolean snapshot;
    public record Pending(long total,JsonNode first){}
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String VISIT_FROM = """
            FROM booking b JOIN trade_party a ON a.id=b.tenant_user_id
            """;
    private static final String VISITS = VISIT_FROM+" WHERE b.owner_user_id=? ";
    private static final String VISIT_FIELDS = """
            SELECT b.id,b.unit_id,b.property_id,b.starts_at,b.status,b.version,b.payment_deadline,
                   b.property_snapshot_json snapshot,COALESCE(NULLIF(a.display_name,''),a.username) tenant,
                   JSON_EXTRACT(b.source_json,'$.arrivalFen') arrival_fen
            """;
    private static final String VISIT_FIELDS_PG = """
            SELECT b.id,b.unit_id,b.property_id,b.starts_at,b.status,b.version,b.payment_deadline,
                   b.property_snapshot_json snapshot,COALESCE(NULLIF(a.display_name,''),a.username) tenant,
                   CAST(b.source_json->>'arrivalFen' AS bigint) arrival_fen
            """;
    public record Visit(long id, Home home, String tenant, Instant startsAt, String status, long version,
                        Instant paymentDeadline, long arrivalFen) {}
    public record Overview(LocalDate today, Visit nextVisit, PageResult<Visit> schedule, long pendingVisits,
                           Visit firstRequest, long pendingOffers, JsonNode firstOffer, List<Home> homes, Summary budget, Bills bills) {}
    public record Bills(long pendingCount,long pendingFen) {}

    private static final String DAY =
            " AND b.starts_at>=? AND b.starts_at<? AND b.status IN ('REQUESTED','ACCEPTED','PAID','ARRIVED','REVIEW')";
    private static final String REQUESTS =
            " JOIN owner_booking_summary s ON s.booking_id=b.id WHERE b.owner_user_id=s.owner_user_id"
            + " AND b.status='REQUESTED' AND s.status='REQUESTED' AND s.owner_user_id=?";
    private static final String VISIT_ORDER = " ORDER BY b.starts_at,b.id";
    private static final String PAID = " AND b.status='PAID' AND b.starts_at>=?";
    // 交易库只借一次连接。日程、最近接待和待处理首项可以指向同一行，不能去重。
    // 汇总始终返回一行，避免空页或没有任何接待时丢失计数和待付金额。
    private static final String SNAPSHOT =
            "WITH totals AS (SELECT (SELECT COUNT(*) FROM booking b WHERE b.owner_user_id=?" + DAY + ") schedule_total,"
            + " (SELECT COUNT(*) FROM booking b" + REQUESTS + ") request_total,"
            + " COALESCE(SUM(pending_bills),0) bills, COALESCE(SUM(pending_fen),0) amount"
            + " FROM owner_contract_summary WHERE owner_user_id=?), slots AS ("
            + " (SELECT 'calendar' kind,v.* FROM (" + VISIT_FIELDS_PG + VISITS + DAY + VISIT_ORDER + " LIMIT ? OFFSET ?) v)"
            + " UNION ALL (SELECT 'paid' kind,v.* FROM (" + VISIT_FIELDS_PG + VISITS + PAID + VISIT_ORDER + " LIMIT 1) v)"
            + " UNION ALL (SELECT 'request' kind,v.* FROM (" + VISIT_FIELDS_PG + VISIT_FROM + REQUESTS + VISIT_ORDER + " LIMIT 1) v))"
            + " SELECT totals.*,slots.* FROM totals LEFT JOIN slots ON TRUE ORDER BY slots.kind,slots.starts_at,slots.id";

    /** 读取下一场已付款接待、选中日期的日程、待办摘要、近期房源和本人钱包。 */
    public Overview overview(BusinessActor actor, int day, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (day != 0 && day != 1) throw bad("日期范围须为今天或明天");
        Instant now = Instant.now();
        LocalDate today = now.atZone(ZONE).toLocalDate();
        LocalDate date = today.plusDays(day);
        Timestamp from = Timestamp.from(date.atStartOfDay(ZONE).toInstant());
        Timestamp to = Timestamp.from(date.plusDays(1).atStartOfDay(ZONE).toInstant());
        long user = actor.userId();
        try(var batch=reads.start()){
            var offersRead=batch.submit("promotion",()->directory.call("promotion","/internal/workspace/offers",user,Pending.class));
            var homesRead=batch.submit("property",()->directory.call("property","/internal/workspace/homes",user,Home[].class));
            var budgetRead=batch.submit("wallet",()->directory.call("wallet","/internal/workspace/budget",user,Summary.class));
            var local=snapshot && db.postgres() ? snapshot(user,from,to,now,page,size)
                    : localOverview(user,from,to,now,page,size,batch.parallel());
            batch.await();
            var quotes=offersRead.get();
            var homes=List.of(homesRead.get());
            var budget=budgetRead.get();
            return new Overview(today,local.next(),local.schedule(),local.requests().total(),
                    local.requests().items().stream().findFirst().orElse(null),quotes.total(),
                    quotes.first(),homes,budget,local.bills()==null?bills(user):local.bills());
        }
    }

    record LocalOverview(Visit next, PageResult<Visit> schedule, PageResult<Visit> requests, Bills bills) {}

    LocalOverview snapshot(long user,Timestamp from,Timestamp to,Instant now,int page,int size) {
        var rows = db.list(SNAPSHOT,user,from,to,user,user,user,from,to,size,(page-1)*size,user,Timestamp.from(now),user);
        var summary = rows.getFirst();
        var calendar = new ArrayList<Visit>(size);
        Visit next = null;
        List<Visit> first = List.of();
        for (Row row : rows) {
            String kind = row.text("kind");
            if (kind == null) continue;
            switch (kind) {
                case "calendar" -> calendar.add(visit(row));
                case "paid" -> next=visit(row);
                case "request" -> first=List.of(visit(row));
                default -> throw new IllegalStateException("未知接待分组");
            }
        }
        return new LocalOverview(next,new PageResult<>(List.copyOf(calendar),page,size,summary.number("schedule_total")),
                new PageResult<>(first,1,1,summary.number("request_total")),
                new Bills(summary.number("bills"),summary.number("amount")));
    }

    LocalOverview localOverview(long user,Timestamp from,Timestamp to,Instant now,int page,int size,boolean parallel){
        long total = db.count("SELECT COUNT(*) FROM booking b WHERE b.owner_user_id=?" + DAY, user, from, to);
        var schedule = db.list((db.postgres() ? VISIT_FIELDS_PG : VISIT_FIELDS) + VISITS + DAY + VISIT_ORDER + " LIMIT ? OFFSET ?",
                user, from, to, size, (page - 1) * size).stream().map(this::visit).toList();
        var next = db.one((db.postgres() ? VISIT_FIELDS_PG : VISIT_FIELDS) + VISITS + PAID + VISIT_ORDER + " LIMIT 1",
                user, Timestamp.from(now));
        var requests = projectedRequests(user);

        return new LocalOverview(next==null?null:visit(next),new PageResult<>(schedule,page,size,total),requests,
                parallel?bills(user):null);
    }
    private PageResult<Visit> projectedRequests(long owner) {
        long total=db.count("SELECT COUNT(*) FROM booking b"+REQUESTS,owner);
        var rows=db.list((db.postgres() ? VISIT_FIELDS_PG : VISIT_FIELDS)+VISIT_FROM+REQUESTS+VISIT_ORDER+" LIMIT 1",owner);
        return new PageResult<>(rows.stream().map(this::visit).toList(),1,1,total);
    }

    private Bills bills(long owner) {
        var row=db.one("SELECT COALESCE(SUM(pending_bills),0) total,COALESCE(SUM(pending_fen),0) amount FROM owner_contract_summary WHERE owner_user_id=?",owner);
        return new Bills(row.number("total"),row.number("amount"));
    }

    /** 按接待时间列出全部待处理请求，允许房东查看已错过接受时间的记录并处理取消。 */
    public PageResult<Visit> requests(BusinessActor actor, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        String where = " AND b.status='REQUESTED'";
        long total = db.count("SELECT COUNT(*) FROM booking b WHERE b.owner_user_id=?" + where, actor.userId());
        var rows = db.list((db.postgres() ? VISIT_FIELDS_PG : VISIT_FIELDS) + VISITS + where + " ORDER BY b.starts_at,b.id LIMIT ? OFFSET ?",
                actor.userId(), size, (page - 1) * size);
        return new PageResult<>(rows.stream().map(this::visit).toList(), page, size, total);
    }

    /** 按当前账号读取准确的一笔预约，兼具其他角色也不能打开他人接待记录。 */
    public Visit visit(BusinessActor actor, long id) {
        actor.require("OWNER");
        Row row = db.one((db.postgres() ? VISIT_FIELDS_PG : VISIT_FIELDS) + VISITS + " AND b.id=?", actor.userId(), id);
        if (row == null) throw missing();
        return visit(row);
    }
    private Visit visit(Row row) {
        String amount = row.text("arrival_fen");
        return new Visit(row.number("id"), home(row, row.number("unit_id")), row.text("tenant"), row.time("starts_at"),
                row.text("status"), row.number("version"), row.time("payment_deadline"), amount == null ? 0 : Long.parseLong(amount));
    }

    private Home home(Row row, Long unit) {
        return HomeCodec.read(row.number("property_id"),unit,json.readTree(row.text("snapshot")));
    }
}
