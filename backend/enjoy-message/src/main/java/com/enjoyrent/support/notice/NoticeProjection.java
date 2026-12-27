package com.enjoyrent.support.notice;

import com.enjoyrent.transport.NoticeDelivery;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.*;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class NoticeProjection implements FactHandler {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final DomainOutbox outbox;
    public boolean accepts(String service,String type){
        return Set.of("trade","promotion","wallet").contains(service) && type.equals("NoticeRequested");
    }
    public void apply(DomainOutbox.Fact e){
        var n=json.treeToValue(e.payload(),NoticeDelivery.class);
        if(n.eventId()!=e.id() || n.recipient()!=e.version())throw new IllegalArgumentException();
        db.update((db.postgres() ? """
            INSERT INTO notification(user_id,event_id,title,subject_type,subject_id,event_source)
              VALUES(?,?,?,?,?,?) ON CONFLICT(event_source,user_id,event_id) DO NOTHING
            """ : """
            INSERT INTO notification(user_id,event_id,title,subject_type,subject_id,event_source)
              VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE id=id
            """),n.recipient(),n.eventId(),n.title(),n.type(),n.subject(),e.source());
        var receipt=db.one("SELECT id,created_at FROM notification WHERE event_source=? AND event_id=? AND user_id=?",
                e.source(),n.eventId(),n.recipient());
        long id=receipt.number("id");
        db.update((db.postgres() ? """
            INSERT INTO business_notice_entry(notice_id,user_id,audience,title,subject_type,subject_id,read_at,
                                              action,booking_id,contract_id,home_title,created_at)
            SELECT id,user_id,?,title,subject_type,subject_id,read_at,?,?,?,?,created_at FROM notification
            WHERE id=? ON CONFLICT(notice_id) DO NOTHING
            """ : """
            INSERT INTO business_notice_entry(notice_id,user_id,audience,title,subject_type,subject_id,read_at,
                                              action,booking_id,contract_id,home_title,created_at)
            SELECT id,user_id,?,title,subject_type,subject_id,read_at,?,?,?,?,created_at FROM notification
            WHERE id=? ON DUPLICATE KEY UPDATE notice_id=notice_id
            """),n.audience(),n.action(),n.booking(),n.contract(),n.home(),id);
        if(e.source().equals("trade"))outbox.change("NoticeVisible","NOTICE",n.eventId(),n.recipient(),
                new NoticeDelivery.Visible(n.eventId(),n.recipient(),id,receipt.time("created_at").toEpochMilli()));
    }
}
