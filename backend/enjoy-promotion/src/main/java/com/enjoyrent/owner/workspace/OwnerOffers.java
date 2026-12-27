package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Cooperation;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import com.enjoyrent.promotion.model.CooperationRecord;
import java.time.*;
import java.util.List;
import java.util.Set;
import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.promotion.service.CooperationService;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Workspace.Home;
import com.enjoyrent.common.api.ApiResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class OwnerOffers {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final CooperationService cooperations;
    private final PlatformTransactionManager transactions;
    @Value("${ms.workspace.summaries:false}")
    private boolean summaries;
    private static final String OFFERS = """
            FROM cooperation c JOIN unit_card u ON u.id=c.unit_id
            JOIN listing_card p ON p.id=u.property_id AND p.owner_user_id=c.owner_user_id

            JOIN author_card a ON a.id=c.creator_user_id
            WHERE c.owner_user_id=?
            """;
    private static final String OFFER_FIELDS = """
            SELECT c.id,c.unit_id,c.created_at,p.id property_id,p.snapshot_json snapshot,
                   COALESCE(NULLIF(a.display_name,''),a.username) creator
            """;
    private static final String EFFECTIVE = """
             CASE WHEN c.status IN ('PENDING','ACTIVE') AND c.expires_at<=CURRENT_TIMESTAMP(3)
                  THEN 'EXPIRED' ELSE c.status END
            """;
    public record Offer(Cooperation quote, Home home, String creator, Instant createdAt) {}

    public record Pending(long total, Offer first) {}

    @PostMapping("/internal/workspace/offers")
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public Pending pending(Authentication auth){
        InternalClient.require("trade");
        return pendingFor(BusinessActor.from(auth));
    }

    Pending pendingFor(BusinessActor actor){
        actor.require("OWNER");
        if (summaries && db.postgres()) return firstPending(actor.userId());
        // Preserve a single repeatable-read transaction across the legacy count,
        // page and quote reads. The one-statement path already has a PG snapshot.
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        return read.execute(status -> {
            var quotes=offers(actor,"PENDING",1,1);
            return new Pending(quotes.total(),quotes.items().stream().findFirst().orElse(null));
        });
    }

    private Pending firstPending(long user){
        // Keep the original joins, visibility, expiry rule and ordering. Only the
        // first visible quote (never an arbitrary owner's quote) leaves the DB.
        Row r=db.one(OFFER_FIELDS + """
                ,COUNT(*) OVER () AS matching,c.owner_user_id,c.creator_user_id,
                 c.arrival_fen,c.deal_fen,c.rules_version,c.expires_at,c.status,c.version,c.reason
                """ + OFFERS + " AND " + EFFECTIVE + "='PENDING' ORDER BY c.id DESC LIMIT 1",user);
        if(r==null)return new Pending(0,null);
        if(r.number("owner_user_id")!=user)throw new SecurityException("报价归属错误");
        var record=new CooperationRecord();
        record.setId(r.number("id"));
        record.setUnitId(r.number("unit_id"));
        record.setOwnerUserId(user);
        record.setCreatorUserId(r.number("creator_user_id"));
        record.setArrivalFen(r.number("arrival_fen"));
        record.setDealFen(r.number("deal_fen"));
        record.setRulesVersion(r.text("rules_version"));
        record.setExpiresAt(r.time("expires_at"));
        record.setStatus(r.text("status"));
        record.setVersion(r.number("version"));
        record.setReason(r.text("reason"));
        return new Pending(r.number("matching"),offer(r,CooperationService.display(record)));
    }

    @GetMapping("/api/owner/workspace/offers")
    public ApiResponse<PageResult<Offer>> offers(Authentication auth, @RequestParam(defaultValue="all") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(offers(BusinessActor.from(auth), status, page, size));
    }
    @GetMapping("/api/owner/workspace/offers/{id}")
    public ApiResponse<Offer> offer(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(offer(BusinessActor.from(auth), id));
    }
    public PageResult<Offer> offers(BusinessActor actor, String status, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (!Set.of("all","PENDING","ACTIVE","REJECTED","EXPIRED","REVOKED").contains(status)) throw bad("合作状态不合法");
        String where = OFFERS + " AND (?='all' OR " + EFFECTIVE + "=?)";
        long total = db.count("SELECT COUNT(*) " + where, actor.userId(), status, status);
        var rows = db.list(OFFER_FIELDS + where + " ORDER BY c.id DESC LIMIT ? OFFSET ?", actor.userId(), status, status, size, (page-1)*size);
        var quotes=cooperations.ownerQuotes(actor,rows.stream().map(r->r.number("id")).toList());
        return new PageResult<>(rows.stream().map(r -> offer(r,quotes.get(r.number("id")))).toList(), page, size, total);
    }

    /** 读取一个属于当前房东的合作及其最新授权状态。 */
    public Offer offer(BusinessActor actor, long id) {
        actor.require("OWNER");
        Row row = db.one(OFFER_FIELDS + OFFERS + " AND c.id=?", actor.userId(), id);
        if (row == null) throw missing();
        return offer(row,cooperations.ownerQuote(id,actor));
    }

    private Offer offer(Row row,Cooperation quote){
        return new Offer(quote,HomeCodec.read(row.number("property_id"),row.number("unit_id"),
                json.readTree(row.text("snapshot"))),row.text("creator"),row.time("created_at"));
    }
}
