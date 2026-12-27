package com.enjoyrent.catalog.cache;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class CreatedFacts implements FactHandler {
    private final BusinessStore db;
    private final DomainOutbox outbox;
    private final PropertyIdBloom bloom;
    public boolean accepts(String service,String type) {
        return service.equals("property") && (type.equals("PropertyCreated") || type.equals("RecheckProperty"));
    }
    public void apply(DomainOutbox.Fact f) {
        if(f.id()!=f.payload().asLong() || db.count("SELECT COUNT(*) FROM rental_property WHERE id=?",f.id())!=1)
            throw missing();
        if(!bloom.confirmCreated(f.id()))throw new IllegalStateException("等待位图确认");
    }
    @PostMapping("/api/admin/property-outbox/{propertyId}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public ApiResponse<Void> replay(@PathVariable long propertyId,Authentication auth) {
        BusinessActor.from(auth).require("ADMIN");
        if(propertyId<=0)throw bad("房源 ID 无效");
        if(db.count("SELECT COUNT(*) FROM domain_event_outbox WHERE event_type='PropertyCreated' AND aggregate_id=?",propertyId)==0)
            throw missing();
        outbox.change("RecheckProperty","PROPERTY",propertyId,outbox.next("RECHECK",propertyId),propertyId);
        return ApiResponse.success(null);
    }
}
