package com.enjoyrent.support.social;

import com.enjoyrent.catalog.cache.PropertyCacheKeys;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
class SocialSubscriptions {
    @Bean
    @ConditionalOnProperty(name="app.phase3.social.notifications.enabled", havingValue="true", matchIfMissing=true)
    RocketSubscription socialNotifications(DomainOutbox outbox, ObjectMapper mapper, SocialService social,
            @Value("${app.phase3.social.notifications.group:enjoy-rent-social-notifications-v1}") String group) {
        return outbox.subscription(Channel.SOCIAL, SocialEvents.PROPERTY + " || " + SocialEvents.FOLLOW,
                group, "SOCIAL_NOTIFICATION_RECORDED", event -> {
                    social.deliver(event.key(), mapper.treeToValue(event.payload(), SocialActivity.class));
                    return true;
                });
    }

    @Bean
    @ConditionalOnProperty(name="app.phase3.social.invalidation.enabled", havingValue="true", matchIfMissing=true)
    RocketSubscription socialStatsInvalidation(DomainOutbox outbox, BusinessCache cache,
            @Value("${app.phase3.social.invalidation.group:enjoy-rent-property-stats-invalidation-v1}") String group) {
        return outbox.subscription(Channel.SOCIAL, SocialEvents.PROPERTY, group, "PROPERTY_STATS_INVALIDATED",
                event -> cache.confirmInvalidation(PropertyCacheKeys.stats(event.id()), event.version()));
    }
}
