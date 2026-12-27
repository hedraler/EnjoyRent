package com.enjoyrent.owner.controller;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.transport.*;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 通过审批的申请号是不可变的住房登记依据，实际建房由房源服务按申请号唯一裁决。 */
@RestController
@RequiredArgsConstructor
public class HousingRegistry implements FactHandler {
    private final BusinessStore db;
    private final ObjectMapper json;

    @PostMapping("/internal/housing/permit")
    public Housing.Permit permit(@RequestBody Housing.Request req) {
        InternalClient.require("property");
        var actor=Delegation.actor();
        if (actor.id()!=req.owner() || !actor.roles().contains("OWNER"))throw forbidden();
        var row=db.one((db.postgres() ? """
            SELECT h.id,p.verified_owner_id,h.rental_property_id
            FROM owner_housing_application h
            JOIN owner_profile p ON p.user_id=h.applicant_user_id
            LEFT JOIN owner_application i ON i.id=h.identity_application_id
            WHERE h.applicant_user_id=? AND h.status='APPROVED'
              AND (h.identity_application_id IS NULL OR (i.status='APPROVED' AND i.applicant_user_id=h.applicant_user_id))
              AND h.property_location=?
              AND CAST((h.certificate_file_ids_json #>> '{0}') AS bigint)=?
            ORDER BY h.id LIMIT 1
            """ : """
            SELECT h.id,p.verified_owner_id,h.rental_property_id
            FROM owner_housing_application h
            JOIN owner_profile p ON p.user_id=h.applicant_user_id
            LEFT JOIN owner_application i ON i.id=h.identity_application_id
            WHERE h.applicant_user_id=? AND h.status='APPROVED'
              AND (h.identity_application_id IS NULL OR (i.status='APPROVED' AND i.applicant_user_id=h.applicant_user_id))
              AND BINARY h.property_location=BINARY ?
              AND CAST(h.certificate_file_ids_json->>'$[0]' AS UNSIGNED)=?
            ORDER BY h.id LIMIT 1
            """),req.owner(),req.address(),req.proof());
        if(row==null)throw conflict("请选择本人已通过认证的住房");
        return new Housing.Permit(row.number("id"),row.number("verified_owner_id"),row.nullable("rental_property_id"));
    }

    @PostMapping("/internal/housing/bind")
    @Transactional
    public void bind(@RequestBody Housing.Link link) {
        InternalClient.require("property");
        confirm(link);
    }
    private void confirm(Housing.Link link) {
        var h=db.one("""
                SELECT rental_property_id FROM owner_housing_application
                WHERE id=? AND status='APPROVED' AND applicant_user_id=? FOR UPDATE
                """,link.applicationId(),link.owner());
        if(h==null)throw missing();
        Long id=h.nullable("rental_property_id");
        if(id!=null && id!=link.propertyId())throw conflict("该住房已登记");
        if(id==null)db.update("UPDATE owner_housing_application SET rental_property_id=? WHERE id=?",
                link.propertyId(),link.applicationId());
    }
    public boolean accepts(String source,String type){
        return source.equals("property") && type.equals("HousingBound");
    }
    public void apply(DomainOutbox.Fact event){
        confirm(json.treeToValue(event.payload(),Housing.Link.class));
    }
}
