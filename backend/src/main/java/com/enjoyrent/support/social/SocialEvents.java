package com.enjoyrent.support.social;

import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

@Component
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
public class SocialEvents {
    static final String PROPERTY = "PropertyInteraction";
    static final String FOLLOW = "UserFollowed";
    private final DomainOutbox outbox;
    private final Set<SocialActivity.Action> actions;

    public SocialEvents(DomainOutbox outbox,
            @Value("${app.phase3.social.actions:LIKE,FAVORITE,COMMENT,FOLLOW}") Set<SocialActivity.Action> actions) {
        this.outbox = outbox;
        this.actions = Set.copyOf(actions);
    }

    boolean recordIfEnabled(SocialActivity activity, Long statsVersion) {
        if (!actions.contains(activity.action())) return false;
        if (activity.action() == SocialActivity.Action.FOLLOW) {
            outbox.record("FOLLOW_" + UUID.randomUUID(), FOLLOW, "USER", activity.recipientId(),
                    null, activity, Channel.SOCIAL, null);
        } else {
            long propertyId = activity.propertyId();
            outbox.record("PROPERTY_INTERACTION_" + propertyId + "_" + statsVersion, PROPERTY, "PROPERTY", propertyId,
                    statsVersion, activity, Channel.SOCIAL, null);
        }
        return true;
    }
}
