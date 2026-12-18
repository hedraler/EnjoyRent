package com.enjoyrent.promotion.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.common.business.OperationAudit;
import com.enjoyrent.promotion.mapper.PromotionEventMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 业务事件服务，负责在原业务事务内保存审计及参与人通知。系统任务使用明确系统身份，消息检查事件不重复通知用户。 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class PromotionEventService {

    private final PromotionEventMapper mapper;
    private final OperationAudit audits;

    /** 保存操作审计，并给去重后的其他参与人写入同事务通知。 */
    public void event(BusinessActor actor, String type, long id, String action, String detail) {
        long eventId = audits.audit(actor, type, id, action, detail);
        if (action.startsWith("MQ_")) {
            return;
        }
        var participants = mapper.participants(type, id);
        if (participants == null) {
            return;
        }
        String title =
                switch (type) {
                    case "BOOKING" -> switch(action) {
                        case "RESCHEDULE" -> "租客已修改看房时间";
                        case "RESCHEDULE_REQUEST" -> "有新的看房改约提议";
                        case "RESCHEDULE_ACCEPTED" -> "看房改约已确认";
                        case "RESCHEDULE_REJECTED" -> "看房改约未通过";
                        case "RESCHEDULE_WITHDRAWN" -> "看房改约提议已撤回";
                        default -> "看房预约有新进度";
                    };
                    case "INTENT" -> "成交意向有新进度";
                    case "REWARD" -> "推广奖励有新进度";
                    case "CONTRACT" -> "合同签约有新进度";
                    case "RENT_BILL" -> "租金账单有新进度";
                    default -> "推广合作有新进度";
                };
        Set<Long> recipients =
                new HashSet<>(List.of(participants.getFirstUser(), participants.getSecondUser()));
        for (long userId : recipients) {
            if (userId != actor.userId()) {
                mapper.notify(userId, eventId, title, type, id);
            }
        }
    }

    /** 明确以系统身份记录数据库补查和奖励任务，不冒充业务参与人。 */
    public void systemEvent(String type, long id, String action, String detail) {
        event(new BusinessActor(0, Set.of("SYSTEM")), type, id, action, detail);
    }
}
