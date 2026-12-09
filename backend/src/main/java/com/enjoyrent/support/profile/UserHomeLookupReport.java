package com.enjoyrent.support.profile;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每个实例只报告本窗口内三类主键查询量，不记录被查询的账号。 */
@Component
@Slf4j
@ConditionalOnProperty(name="app.phase4.home-lookup-report-enabled",havingValue="true")
public class UserHomeLookupReport {
    private final MeterRegistry registry;
    private long lastFound,lastMissing,lastDisabled;

    public UserHomeLookupReport(MeterRegistry registry) { this.registry=registry; }

    @Scheduled(fixedDelayString="${app.phase4.home-lookup-report-ms:300000}")
    public synchronized void report() {
        long found=count("found"), missing=count("missing"), disabled=count("disabled");
        if (found!=lastFound || missing!=lastMissing || disabled!=lastDisabled)
            log.info("USER_HOME_LOOKUPS found={} missing={} disabled={}",found-lastFound,missing-lastMissing,disabled-lastDisabled);
        lastFound=found;
        lastMissing=missing;
        lastDisabled=disabled;
    }

    private long count(String result) {
        return (long)registry.counter("enjoyrent.user.home.lookup","result",result).count();
    }
}
