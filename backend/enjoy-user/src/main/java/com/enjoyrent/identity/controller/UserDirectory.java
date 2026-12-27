package com.enjoyrent.identity.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.identity.service.PublicProfiles;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.transport.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class UserDirectory {
    private final BusinessStore db;
    private final PublicProfiles profiles;
    private final FileReferenceValidator files;

    public record Author(long userId,String username,String displayName,String bio,Long avatarFileId) {}

    @GetMapping("/api/users/{id}/profile")
    public ApiResponse<Author> profile(@PathVariable long id) {
        if (id<=0)throw missing();
        PublicIdentity u=profiles.page(id-1,1).stream()
                .filter(v->v.userId()==id && v.enabled()).findFirst().orElseThrow(()->missing());
        return ApiResponse.success(new Author(id,u.username(),u.displayName(),u.bio(),u.avatarFileId()));
    }

    @PostMapping("/internal/users/page")
    public List<PublicIdentity> page(@RequestBody PublicIdentity.Page query) {
        InternalClient.require("message","promotion","trade","property","wallet");
        return profiles.page(query.after(),query.limit());
    }

    @PostMapping("/internal/files/check")
    public void check(@RequestBody PublicIdentity.Attachment input) {
        InternalClient.require("property","promotion","trade");
        if(input.ids()==null || input.ids().size()>40 || input.owner()<=0)throw bad("文件引用无效");
        FilePurpose purpose=FilePurpose.valueOf(input.purpose());
        String source=Delegation.current().source();
        if(purpose!=FilePurpose.PUBLIC_IMAGE && !(source.equals("trade") && purpose==FilePurpose.LEASE_EVIDENCE)
                && !(source.equals("property") && purpose==FilePurpose.PROPERTY_OWNERSHIP))throw forbidden();
        for(var id:input.ids())files.require(id,input.owner(),purpose);
    }

    @PostMapping("/internal/users/owners")
    public List<PublicIdentity.Owner> owners(@RequestBody Display.Keys ids) {
        InternalClient.require("trade","promotion");
        if(ids.ids().isEmpty())return List.of();
        return db.list("SELECT user_id,verified_owner_id FROM owner_profile WHERE user_id IN ("+
                String.join(",",java.util.Collections.nCopies(ids.ids().size(),"?"))+")",ids.ids().toArray()).stream()
                .map(r->new PublicIdentity.Owner(r.number("user_id"),r.number("verified_owner_id"))).toList();
    }

    @PostMapping("/internal/users/owner")
    public PublicIdentity.Owner owner(@RequestBody Long id) {
        InternalClient.require("property","trade","promotion");
        var row=db.one("SELECT verified_owner_id FROM owner_profile WHERE user_id=?",id);
        return new PublicIdentity.Owner(id,row==null?null:row.number("verified_owner_id"));
    }
}
