package com.enjoyrent.edge;

import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.enjoyrent.common.api.ApiResponse;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerResponse;

/** Per-instance Sentinel limits, applied to the same route IDs as the gateway.
 * Configuration is loaded once at startup with the versioned Nacos configuration.
 */
@Component @Profile("cloud")
final class EdgeFlow {
    private final int standard,search,vector,agent;

    EdgeFlow(SentinelGatewayFilter filter,
             @Value("${ms.edge.route-qps:1000}") int standard,
             @Value("${ms.edge.search-qps:300}") int search,
             @Value("${ms.edge.vector-qps:80}") int vector,
             @Value("${ms.edge.agent-qps:60}") int agent){
        if(filter==null || standard<1 || search<1 || vector<1 || agent<1)
            throw new IllegalArgumentException("Gateway limits must be positive");
        this.standard=standard;
        this.search=search;
        this.vector=vector;
        this.agent=agent;
    }

    Set<GatewayFlowRule> rules(Map<String,String> paths) {
        Set<GatewayFlowRule> rules=new HashSet<>();
        paths.forEach((id,path)->{
            int rate=path.matches("/api/rent-assistant/(destinations/resolve|commutes/estimate)") ? Math.min(agent, 8) :
                    path.startsWith("/api/rent-assistant/vector-") ? vector :
                    id.startsWith("search-") ? search : id.startsWith("agent-") ? agent : standard;
            rules.add(new GatewayFlowRule(id).setIntervalSec(1).setCount(rate));
        });
        return rules;
    }

    void install(Map<String,String> paths){
        var rules=rules(paths);
        if(rules.isEmpty() || rules.stream().anyMatch(rule->!GatewayRuleManager.isValidRule(rule)))
            throw new IllegalStateException("Invalid Sentinel gateway limits");
        GatewayCallbackManager.setBlockHandler((exchange,ex)->ServerResponse.status(429)
                .contentType(MediaType.APPLICATION_JSON).header("Retry-After","1")
                .bodyValue(ApiResponse.failure(42901,"请求过于频繁")));
        GatewayRuleManager.loadRules(rules);
        if(!GatewayRuleManager.getRules().equals(rules))
            throw new IllegalStateException("Sentinel did not install all gateway limits");
    }
}
