package com.enjoyrent.discovery;

import java.time.Duration;
import java.util.List;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Configuration(proxyBeanMethods = false)
@LoadBalancerClients(defaultConfiguration = InstancePool.class)
public class DiscoveryPools {}

// Loaded only in the named LoadBalancer child context. No unfiltered parent supplier.
class InstancePool {
    @Bean
    ServiceInstanceListSupplier verifiedInstances(Environment environment, ServiceTargets targets) {
        String name = environment.getRequiredProperty(LoadBalancerClientFactory.PROPERTY_NAME);
        return new ServiceInstanceListSupplier() {
            @Override public String getServiceId() { return name; }
            @Override public Flux<List<ServiceInstance>> get() {
                return Mono.fromCallable(() -> targets.instances(name))
                        .subscribeOn(Schedulers.boundedElastic())
                        .timeout(Duration.ofMillis(800))
                        .onErrorReturn(List.of()).flux();
            }
        };
    }
}
