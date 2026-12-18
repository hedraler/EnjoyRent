package com.enjoyrent.owner.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enjoyrent.owner.mapper.ReviewEventMapper;
import com.enjoyrent.owner.model.ReviewEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 审核历史业务组件，负责在审核事务内新增不可变事件并查询对象历史。身份审核与房源审核复用同一留痕约定，事件与状态变更共同提交。 */
@Service @RequiredArgsConstructor
public class ReviewAuditService {
    private final ReviewEventMapper events;

    /** 在调用方事务中记录一次审核，不允许单独提交事件造成状态与历史分离。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String type, long id, int revision, long reviewer, String decision, String reason) {
        ReviewEvent event = new ReviewEvent();
        event.setSubjectType(type); event.setSubjectId(id); event.setRevisionNumber(revision);
        event.setReviewerUserId(reviewer); event.setDecision(decision); event.setReason(reason);
        if (events.insert(event) != 1) throw new IllegalStateException("审核记录保存失败");
    }

    /** 按时间顺序查询指定对象的审核历史，仅由已经完成业务权限校验的服务调用。 */
    public List<ReviewEvent> history(String type, long id) {
        return events.selectList(new LambdaQueryWrapper<ReviewEvent>().eq(ReviewEvent::getSubjectType, type)
                .eq(ReviewEvent::getSubjectId, id).orderByAsc(ReviewEvent::getId));
    }

    /** 仅传已授权的本页对象，兼顾每个对象的审核顺序和整页的查询次数。 */
    public Map<Long,List<ReviewEvent>> pageHistory(String type, List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return events.selectList(new LambdaQueryWrapper<ReviewEvent>().eq(ReviewEvent::getSubjectType, type)
                        .in(ReviewEvent::getSubjectId, ids).orderByAsc(ReviewEvent::getId))
                .stream().collect(Collectors.groupingBy(ReviewEvent::getSubjectId));
    }
}
