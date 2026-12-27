package com.enjoyrent.support;
import com.enjoyrent.support.ProfileContracts.*;
import com.enjoyrent.support.profile.MembershipAge;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.identity.service.PublicProfiles;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.enjoyrent.common.business.BusinessRules.*;

@Service @RequiredArgsConstructor @Transactional
public class ProfileService {
    private final FileReferenceValidator files;
    private final BusinessStore db;
    private final PublicProfiles profiles;
    /** 本人读取展示资料，尚未设置时以登录名作为默认展示名。 */
    @Transactional(readOnly=true)
    public Profile profile(BusinessActor actor) {
        Row row=db.one("""
                SELECT u.id,u.username,u.created_at,COALESCE(p.display_name,u.username) display_name,
                       COALESCE(p.bio,'') bio,p.avatar_file_id,p.email,p.contact
                FROM app_user u LEFT JOIN user_profile p ON p.user_id=u.id WHERE u.id=?
                """,actor.userId());
        if(row==null) throw missing();
        var age=MembershipAge.at(row.time("created_at"),java.time.Instant.now());
        return new Profile(row.number("id"),row.text("username"),row.text("display_name"),row.text("bio"),
                row.nullable("avatar_file_id"),row.text("email"),row.text("contact"),age.joinedOn(),age.years());
    }
    /** 保存本人的展示名和简介，不能通过资料接口修改角色或实名核实记录。 */
    public Profile updateProfile(ProfileUpdate input,BusinessActor actor) {
        if(input.avatarFileId()!=null) files.require(input.avatarFileId(),actor.userId(),FilePurpose.PUBLIC_IMAGE);
        db.update((db.postgres() ? """
                INSERT INTO user_profile(user_id,display_name,bio,avatar_file_id,email,contact)
                VALUES(?,?,?,?,NULLIF(?,''),NULLIF(?,''))
                ON CONFLICT(user_id) DO UPDATE SET display_name=EXCLUDED.display_name,bio=EXCLUDED.bio,
                  avatar_file_id=COALESCE(EXCLUDED.avatar_file_id,user_profile.avatar_file_id),
                  email=CASE WHEN CAST(? AS text) IS NULL THEN user_profile.email ELSE EXCLUDED.email END,
                  contact=CASE WHEN CAST(? AS text) IS NULL THEN user_profile.contact ELSE EXCLUDED.contact END
                """ : """
                INSERT INTO user_profile(user_id,display_name,bio,avatar_file_id,email,contact)
                VALUES(?,?,?,?,NULLIF(?,''),NULLIF(?,'')) AS incoming
                ON DUPLICATE KEY UPDATE display_name=incoming.display_name,bio=incoming.bio,
                  avatar_file_id=COALESCE(incoming.avatar_file_id,user_profile.avatar_file_id),
                  email=IF(? IS NULL,user_profile.email,incoming.email),
                  contact=IF(? IS NULL,user_profile.contact,incoming.contact)
                """),actor.userId(),input.displayName(),input.bio(),input.avatarFileId(),input.email(),input.contact(),
                input.email(),input.contact());
        profiles.changed(actor.userId());
        return profile(actor);
    }
}
