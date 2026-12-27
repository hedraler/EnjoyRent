package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.messaging.DomainOutbox.Fact;

/** 处理器在本服务收件事务中运行。抛异常将回滚本次回执并触发 Broker 重投。 */
public interface FactHandler {
    boolean accepts(String source,String eventType);
    void apply(Fact event);

    /** 在本库事务外请求所需的权威快照。返回的动作和消费回执同事务提交。 */
    default Runnable prepare(Fact event){return ()->apply(event);}
}
