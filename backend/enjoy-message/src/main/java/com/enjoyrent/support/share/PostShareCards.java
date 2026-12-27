package com.enjoyrent.support.share;

import com.enjoyrent.support.SupportContracts.SharedPost;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static com.enjoyrent.common.business.BusinessRules.*;

@Component
@RequiredArgsConstructor
public class PostShareCards {
    private final InternalClient client;
    public static final String MESSAGE_SELECT = """
        SELECT m.id,m.sender_user_id,m.body,m.created_at,m.request_id,m.context_type,m.context_id,s.post_id
        FROM consultation_message m LEFT JOIN message_post_share s ON s.message_id=m.id
        """;
    public static SharedPost hidden(long id) {return new SharedPost(id,false,null,null,null,null,null);}
    public SharedPost require(long id){
        var post=visible(List.of(id)).get(id);
        if(post==null)throw missing();
        return post;
    }
    public Map<Long,SharedPost> visible(List<Long> ids){
        if(ids.isEmpty())return Map.of();
        try {
            var result=new HashMap<Long,SharedPost>();
            for(var p:client.call("promotion","/internal/posts/cards",new Display.Keys(ids),Display.Post[].class)) {
                result.put(p.id(),new SharedPost(p.id(),true,p.title(),p.body(),p.photo(),p.author(),p.name()));
            }
            return result;
        } catch(ResponseStatusException unavailable) {return Map.of();}
    }
}
