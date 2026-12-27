package com.enjoyrent.admin;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.business.AuditReader;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.AuditTrail.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 各库以 (created_at,id) 降序返回有界页。归并只保留每个来源的当前窗口。 */
@RestController @RequiredArgsConstructor
public class AuditController {
    private final AuditReader reader;
    private final InternalClient rpc;
    private final AdminReads reads;
    private static final List<String> REMOTE = List.of("property", "promotion", "trade", "wallet", "message", "search");
    private static final Comparator<Event> ORDER=Comparator.comparing(Event::createdAt)
            .thenComparingLong(Event::id).thenComparing(Event::service).reversed();

    /** 按来源核验窗口，防止缺页、异常总数和错置来源被当成可归并的流水。 */
    private Batch read(String name, BusinessActor admin, Cursor cursor) {
        var batch = name.equals("user") ? reader.local(admin, cursor)
                : rpc.call(name, "/internal/admin/events", cursor, Batch.class);
        if (batch == null || batch.items() == null || batch.total() < 0 || batch.items().size() > cursor.size()
                || cursor.before() == null && batch.items().size() != Math.min(cursor.size(), batch.total())
                || cursor.before() != null && batch.total() != 0) {
            throw AdminReads.unavailable();
        }
        var before = cursor.before();
        long lastId = cursor.id();
        for (var event : batch.items()) {
            if (event == null || !name.equals(event.service()) || event.createdAt() == null || event.id() <= 0) {
                throw AdminReads.unavailable();
            }
            if (before != null && (event.createdAt().isAfter(before)
                    || event.createdAt().equals(before) && event.id() >= lastId)) {
                throw AdminReads.unavailable();
            }
            before = event.createdAt();
            lastId = event.id();
        }
        return batch;
    }

    /** 首批按服务并行读取并精确计数，后续按当前归并队列需要补充单个来源的有序窗口。 */
    @GetMapping("/api/admin/operation-events")
    public ApiResponse<PageResult<Event>> events(Authentication auth,@RequestParam(defaultValue="1")int page,
                                                  @RequestParam(defaultValue="20")int size) {
        var admin=BusinessActor.from(auth);
        admin.require("ADMIN");
        PageResult.validate(page,size);
        int skip=(page-1)*size,window=Math.min(200,page*size);
        long total=0;
        var queue=new PriorityQueue<Deque<Event>>((a,b)->ORDER.compare(a.getFirst(),b.getFirst()));
        var remaining=new HashMap<String,Long>();
        var initial = reads.collect(admin, REMOTE, name -> read(name, admin, new Cursor(null, 0, window)));
        for (var result : initial.entrySet()) {
            String name = result.getKey();
            var batch = result.getValue();
            total = Math.addExact(total, batch.total());
            remaining.put(name,batch.total()-batch.items().size());
            if(!batch.items().isEmpty())queue.add(new ArrayDeque<>(batch.items()));
        }
        List<Event> items=new ArrayList<>(size);
        if(skip<total)while(!queue.isEmpty() && items.size()<size){
            var rows=queue.remove();
            var entry=rows.removeFirst();
            if(skip>0)skip--;else items.add(entry);
            String name=entry.service();
            if(rows.isEmpty() && items.size()<size && remaining.get(name)>0){
                var next=read(name,admin,new Cursor(entry.createdAt(),entry.id(),window));
                if (next.items().size() != Math.min(window, remaining.get(name))) {
                    throw AdminReads.unavailable();
                }
                remaining.put(name,remaining.get(name)-next.items().size());
                rows.addAll(next.items());
            }
            if(!rows.isEmpty())queue.add(rows);
        }
        return ApiResponse.success(new PageResult<>(items,page,size,total));
    }
}
