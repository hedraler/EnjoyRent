package com.enjoyrent.identity.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.transport.PublicIdentity;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class PublicProfiles {
    private final BusinessStore db;
    private final DomainOutbox outbox;

    public List<PublicIdentity> page(long after,int limit) {
        if(limit<1 || limit>500 || after<0)throw new IllegalArgumentException();
        return db.list((db.postgres() ? """
          SELECT u.id,u.username,u.enabled,u.created_at,
          COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio,p.avatar_file_id,
          COALESCE(v.revision,0) revision,
          (SELECT string_agg(role,',' ORDER BY role) FROM user_role WHERE user_id=u.id) roles
          FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id
          LEFT JOIN fact_version v ON v.object_kind='PROFILE' AND v.object_key=CAST(u.id AS text)
          WHERE u.id>? ORDER BY u.id LIMIT ?
          """ : """
          SELECT u.id,u.username,u.enabled,u.created_at,
          COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio,p.avatar_file_id,
          COALESCE(v.revision,0) revision,
          (SELECT GROUP_CONCAT(role ORDER BY role) FROM user_role WHERE user_id=u.id) roles
          FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id
          LEFT JOIN fact_version v ON v.object_kind='PROFILE' AND v.object_key=CAST(u.id AS CHAR CHARACTER SET ascii)
          WHERE u.id>? ORDER BY u.id LIMIT ?
          """),after,limit).stream().map(r->{
              boolean enabled=r.number("enabled")==1;
              return new PublicIdentity(r.number("id"),enabled?r.text("username"):"",
                  enabled?r.text("display_name"):"账号已停用",enabled?r.text("bio"):"",
                  enabled?r.nullable("avatar_file_id"):null,enabled,
                  !enabled || r.text("roles")==null?List.of():List.of(r.text("roles").split(",")),
                  r.time("created_at"),r.number("revision"));
        }).toList();
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void changed(long user) {
        long revision=outbox.next("PROFILE",user);
        PublicIdentity profile=page(user-1,1).getFirst();
        if (profile.userId()!=user || profile.revision()!=revision)throw new IllegalStateException("资料版本不匹配");
        outbox.change("ProfileChanged","USER",user,revision,profile);
    }
}
