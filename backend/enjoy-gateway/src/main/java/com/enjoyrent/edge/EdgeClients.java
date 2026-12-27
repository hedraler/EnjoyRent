package com.enjoyrent.edge;

import io.netty.channel.ChannelOption;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

@Configuration(proxyBeanMethods = false)
class EdgeClients {
    @Bean(destroyMethod = "dispose")
    ConnectionProvider sessionPool() {
        return ConnectionProvider.builder("session").maxConnections(64)
                .pendingAcquireTimeout(Duration.ofMillis(400)).pendingAcquireMaxCount(128)
                .maxIdleTime(Duration.ofSeconds(15)).build();
    }

    @Bean @LoadBalanced
    WebClient.Builder discoverySession(@Qualifier("sessionPool") ConnectionProvider pool) {
        return builder(pool);
    }

    @Bean
    WebClient.Builder directSession(@Qualifier("sessionPool") ConnectionProvider pool) {
        return builder(pool);
    }

    private WebClient.Builder builder(ConnectionProvider pool) {
        var client = HttpClient.create(pool).option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 1000)
                .followRedirect(false).disableRetry(true).responseTimeout(Duration.ofSeconds(3));
        return WebClient.builder().clientConnector(new ReactorClientHttpConnector(client));
    }
}
