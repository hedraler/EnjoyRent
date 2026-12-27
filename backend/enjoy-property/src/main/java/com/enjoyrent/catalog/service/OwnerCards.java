package com.enjoyrent.catalog.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Workspace.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.bad;

@RestController
@RequiredArgsConstructor
public class OwnerCards {
    private final BusinessStore db;
    private final ObjectMapper json;
    private long owner(Authentication auth) {
        InternalClient.require("trade");
        var actor=BusinessActor.from(auth);
        actor.require("OWNER");
        return actor.userId();
    }

    /** 无预约的草稿和历史房源也可以筛选。只核对受托房东的当前归属。 */
    @PostMapping("/internal/workspace/owned")
    public boolean owned(Authentication auth, @RequestBody Long propertyId) {
        long user = owner(auth);
        return propertyId != null && propertyId > 0 && db.count(
                "SELECT COUNT(*) FROM rental_property WHERE id=? AND owner_user_id=?", propertyId,user) == 1;
    }

    @PostMapping("/internal/workspace/homes")
    public List<Home> recent(Authentication auth) {
        return db.list("""
            SELECT p.id,r.snapshot_json snapshot FROM rental_property p JOIN property_revision r
            ON r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE p.owner_user_id=? ORDER BY p.updated_at DESC,p.id DESC LIMIT 3
            """,owner(auth)).stream().map(row->HomeCodec.read(row.number("id"),null,
                json.readTree(row.text("snapshot")))).toList();
    }

    @PostMapping("/internal/workspace/options")
    public List<Option> options(Authentication auth,@RequestBody Display.Page page) {
        if(page.after()<0 || page.limit()<1 || page.limit()>250)throw bad("分页参数错误");
        return db.list((db.postgres() ? """
            SELECT p.id, COALESCE(NULLIF((r.snapshot_json #>> '{input,community}'),''),NULLIF((r.snapshot_json #>> '{input,title}'),''),
                CONCAT('房源 #',p.id)) name, (r.snapshot_json #>> '{input,title}') title,
                COALESCE((r.snapshot_json #>> '{input,address}'),'') address,
                JSON_VALUE(r.snapshot_json,'$.input.photoFileIds[0]' RETURNING bigint) photo
            FROM rental_property p LEFT JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE p.owner_user_id=? AND p.id>? ORDER BY p.id LIMIT ?
            """ : """
            SELECT p.id, COALESCE(NULLIF(r.snapshot_json->>'$.input.community',''),NULLIF(r.snapshot_json->>'$.input.title',''),
                CONCAT('房源 #',p.id)) name, r.snapshot_json->>'$.input.title' title,
                COALESCE(r.snapshot_json->>'$.input.address','') address,
                JSON_VALUE(r.snapshot_json,'$.input.photoFileIds[0]' RETURNING UNSIGNED) photo
            FROM rental_property p LEFT JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE p.owner_user_id=? AND p.id>? ORDER BY p.id LIMIT ?
            """),owner(auth),page.after(),page.limit()).stream().map(r->new Option(r.number("id"),r.text("name"),
                    r.text("title"),r.text("address"),r.nullable("photo"))).toList();
    }
}
