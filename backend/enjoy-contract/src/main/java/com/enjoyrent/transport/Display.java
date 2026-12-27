package com.enjoyrent.transport;

import java.util.List;

/** 批量公开展示契约。仅传当前有权公开的摘要。 */
public final class Display {
    private Display() {}
    public record Interests(long id,long author,Long owner,Long ownerRef){}
    public record Parties(long owner,long creator) {}
    public record Keys(List<Long> ids) {
        public Keys {
            if (ids==null || ids.size()>500 || ids.stream().anyMatch(i->i==null || i<=0))
                throw new IllegalArgumentException("无效展示编号");
            ids=List.copyOf(ids);
        }
    }
    /** ES 的排序已经确定。只传稳定主键和公开版本，所有显示资格由源端批量复核。 */
    public record VersionedPost(long id,long version){
        public VersionedPost {
            if(id<=0 || version<0)throw new IllegalArgumentException("无效帖子引用");
        }
    }
    public record PostWindow(List<VersionedPost> candidates,int skip,int take){
        public static final int MAX_CANDIDATES=4096;
        public PostWindow {
            if(candidates==null || candidates.isEmpty() || candidates.size()>MAX_CANDIDATES ||
                    skip<0 || skip>500000 || take<0 || take>50)
                throw new IllegalArgumentException("无效检索区间");
            candidates=List.copyOf(candidates);
            if(candidates.stream().map(VersionedPost::id).distinct().count()!=candidates.size())
                throw new IllegalArgumentException("重复帖子编号");
        }
    }
    public record Post(long id,String title,String body,Long photo,long author,String name) {}
    public record Home(long id,long version,boolean visible,String title,Long photo) {}
    public record Comment(long id,long propertyId,long version,Long replyTo,boolean deleted,String body) {}
    public record Follow(long from,long to,boolean active,long version) {}
    /** 公开对象的有序版本集合，不传正文、账号或源表记录。 */
    public record Revisions(long count,String digest) {
        public Revisions {
            if(count<0 || digest==null || !digest.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("版本摘要不完整");
        }
    }
    public record IndexBoundary(long eventPosition,Revisions revisions) {
        public IndexBoundary {
            if(eventPosition<0 || revisions==null)throw new IllegalArgumentException("快照边界不完整");
        }
    }
    public record Page(long after,int limit) {}
    public record FollowPage(long from,long to,int limit) {}
    public record LetterKey(long noticeId,String type,long id,Long eventId,String action) {}
}
