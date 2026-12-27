package com.enjoyrent.common.business;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.AuditTrail.*;
import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class AuditReader {
    private final BusinessStore db;
    private final ServiceDirectory here;

    @PostMapping("/internal/admin/events")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Batch page(Authentication auth,@RequestBody Cursor cursor) {
        InternalClient.require("user");
        return local(BusinessActor.from(auth),cursor);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Batch local(BusinessActor actor,Cursor cursor){
        actor.require("ADMIN");
        if(cursor.size()<1 || cursor.size()>200 || (cursor.before()!=null && cursor.id()<1))
            throw BusinessRules.bad("审计查询范围不正确");
        String query="SELECT * FROM operation_event ";
        String order=" ORDER BY created_at DESC,id DESC LIMIT ?";
        var time=cursor.before();
        var rows=time==null?db.list(query+order,cursor.size()):db.list(
                query+"WHERE created_at<? OR (created_at=? AND id<?)"+order,
                Timestamp.from(time),Timestamp.from(time),cursor.id(),cursor.size());
        var items=rows.stream().map(r->new Event(here.self(),r.number("id"),r.nullable("actor_user_id"),
                r.text("actor_kind"),r.text("subject_type"),r.number("subject_id"),r.text("action"),
                r.text("detail"),r.time("created_at"))).toList();
        return new Batch(items,time==null?db.count("SELECT COUNT(*) FROM operation_event"):0);
    }
}
