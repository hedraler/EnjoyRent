package com.enjoyrent.catalog.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class HomeFacts {
    private final BusinessStore db;
    private final DomainOutbox outbox;
    private static final String SELECT="""
        SELECT r.id,r.version, (r.published AND r.status='APPROVED') visible,
          v.snapshot_json->>'$.input.title' title, v.snapshot_json->>'$.input.photoFileIds[0]' photo
        FROM rental_property r LEFT JOIN property_revision v
            ON v.property_id=r.id AND v.revision_number=r.revision_number
        """;
    private static final String SELECT_PG="""
        SELECT r.id,r.version, (r.published AND r.status='APPROVED') visible,
          (v.snapshot_json #>> '{input,title}') title, (v.snapshot_json #>> '{input,photoFileIds,0}') photo
        FROM rental_property r LEFT JOIN property_revision v
            ON v.property_id=r.id AND v.revision_number=r.revision_number
        """;

    @PostMapping("/internal/homes/host")
    public long owner(@RequestBody Long id) {
        InternalClient.require("message","promotion","trade");
        var row=db.one("SELECT owner_user_id FROM rental_property WHERE id=? AND status='APPROVED' AND published=TRUE",id);
        if(row==null)throw missing();
        return row.number("owner_user_id");
    }
    @PostMapping("/internal/homes/visibility")
    public List<long[]> visible(@RequestBody Display.Keys query) {
        InternalClient.require("message","promotion","trade","search");
        if(query.ids().isEmpty())return List.of();
        String ids=String.join(",",Collections.nCopies(query.ids().size(),"?"));
        return db.list("SELECT id,version FROM rental_property WHERE status='APPROVED' AND published=TRUE AND id IN ("+ids+")",
                query.ids().toArray()).stream().map(r->new long[]{r.number("id"),r.number("version")}).toList();
    }

    @PostMapping("/internal/homes/page")
    public List<Display.Home> page(@RequestBody Display.Page page) {
        InternalClient.require("message","promotion");
        if(page.after()<0 || page.limit()<1 || page.limit()>500)throw bad("分页参数不正确");
        return db.list((db.postgres() ? SELECT_PG : SELECT)+" WHERE r.id>? ORDER BY r.id LIMIT ?",page.after(),page.limit())
                .stream().map(this::snapshot).toList();
    }
    private Display.Home snapshot(BusinessStore.Row r) {
        boolean visible=r.number("visible")==1;
        String photo=r.text("photo");
        return new Display.Home(r.number("id"),r.number("version"),visible,visible?r.text("title"):null,
                visible && photo!=null && photo.matches("[0-9]+")?Long.valueOf(photo):null);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void publish(long id){
        var home=snapshot(db.one((db.postgres() ? SELECT_PG : SELECT)+" WHERE r.id=?",id));
        outbox.change("HomeChanged","PROPERTY",id,home.version(),home);
    }
}
