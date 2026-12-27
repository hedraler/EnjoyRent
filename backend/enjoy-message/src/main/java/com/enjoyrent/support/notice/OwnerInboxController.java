package com.enjoyrent.support.notice;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class OwnerInboxController {
    private final BusinessNoticeService notices;
    private final BusinessStore db;

    @GetMapping("/api/owner/workspace/notices")
    public ApiResponse<BusinessNoticeService.OwnerInbox> notices(Authentication auth,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="8") int size){
        return ApiResponse.success(notices.ownerInbox(BusinessActor.from(auth),page,size));
    }

    @PostMapping("/internal/workspace/contacts")
    public List<Workspace.LastContact> contacts(Authentication auth,@RequestBody Display.Keys keys) {
        InternalClient.require("trade");
        var owner=BusinessActor.from(auth);
        owner.require("OWNER");
        if(keys.ids().isEmpty())return List.of();
        List<Object> params=new ArrayList<>();
        params.add(owner.userId());
        params.add(owner.userId());
        params.add(owner.userId());
        params.addAll(keys.ids());
        params.add(owner.userId());
        return db.list("""
            WITH contacts AS (
              SELECT id,CASE WHEN user_low=? THEN user_high ELSE user_low END tenant
              FROM conversation WHERE legacy_only=FALSE AND
                ((user_low=? AND low_scope='OWNER' AND high_scope='PERSONAL')
                OR (user_high=? AND high_scope='OWNER' AND low_scope='PERSONAL'))
            ), recent AS (
              SELECT c.tenant,m.id,m.created_at,
                ROW_NUMBER() OVER(PARTITION BY c.tenant ORDER BY m.created_at DESC,m.id DESC) rn
              FROM contacts c JOIN consultation_message m ON c.id=m.conversation_id
              WHERE c.tenant IN (%s) AND m.sender_user_id IN (?,c.tenant)
            )
            SELECT tenant,id,created_at FROM recent WHERE rn=1
            """.formatted(String.join(",",Collections.nCopies(keys.ids().size(),"?"))),params.toArray())
            .stream().map(r->new Workspace.LastContact(r.number("tenant"),r.number("id"),r.time("created_at"))).toList();
    }
}
