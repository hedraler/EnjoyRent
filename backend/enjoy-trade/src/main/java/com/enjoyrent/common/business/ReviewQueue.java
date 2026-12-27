package com.enjoyrent.common.business;

import com.enjoyrent.common.security.BusinessActor;
import java.util.ArrayList;
import java.util.Set;

import static com.enjoyrent.common.business.BusinessRules.bad;

/** 管理队列使用同一组有界筛选条件查询明细和总数，表别名与可选状态均为服务端常量。 */
public enum ReviewQueue {
    BOOKINGS("b.", "REQUESTED", "ACCEPTED", "PAID", "ARRIVED", "CANCELLED", "EXPIRED", "REVIEW", "NO_SHOW"),
    INTENTS("i.", "DRAFT", "REVIEW", "ACTIVE", "DISPUTED", "CANCELLED", "EXPIRED", "REJECTED", "ENDED"),
    REWARDS("r.", "WAITING", "DISPUTED", "SETTLED", "REJECTED"),
    CONTRACTS("c.", "PENDING_SIGNATURE", "SIGNED", "ACTIVE", "CANCELLED", "EXPIRED", "DISPUTED", "ENDED"),
    CASES("", "OPEN", "CLOSED");

    private final String prefix;
    private final Set<String> states;

    /** 为每种管理队列固定表别名和允许查询的状态集合。 */
    ReviewQueue(String prefix, String... states) {
        this.prefix = prefix;
        this.states = Set.of(states);
    }

    /** 封装可以同时用于列表和计数查询的条件片段及按顺序绑定的参数。 */
    public record Filter(String sql, Object[] values) {}

    /** 确认管理员权限后按编号与状态生成查询条件，成交意向的待审范围同时包含争议记录。 */
    public Filter filter(BusinessActor actor, Long id, String status) {
        actor.require("ADMIN");
        var clauses = new ArrayList<String>();
        var parameters = new ArrayList<>();
        if (id != null) {
            if (id <= 0) throw bad("编号必须为正整数");
            clauses.add(prefix + "id=?");
            parameters.add(id);
        }
        if (this == INTENTS && "PENDING_REVIEW".equals(status)) {
            clauses.add("i.status IN ('REVIEW','DISPUTED')");
        } else if (status != null && !status.isEmpty()) {
            if (!states.contains(status)) throw bad("业务状态不合法");
            clauses.add(prefix + "status=?");
            parameters.add(status);
        }
        return new Filter(clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses), parameters.toArray());
    }
}
