package com.enjoyrent.infrastructure.messaging;

/** 出站或消费步骤的日志身份，由事件所属业务模块提供原对象、任务种类及稳定 Key。 */
public interface MessageTask {
    /** 返回产生事件的业务对象主键。 */
    long aggregateId();

    /** 返回日志中的任务类别。 */
    String kind();

    /** 返回可跨重试与重启关联的事件标识。 */
    String key();
}
