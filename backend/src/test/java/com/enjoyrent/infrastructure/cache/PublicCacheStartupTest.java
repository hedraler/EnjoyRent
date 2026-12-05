package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.misc.CompletableFutureWrapper;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PublicCacheStartupTest {
    private final ObjectProvider<RedissonClient> clients = mock();
    private final PublicCacheGuards guards = new PublicCacheGuards(mock(),clients,Set.of(42L),true,"isolated:","master");

    @Test void offlineClientDoesNotBlockApplicationStartup() {
        when(clients.getObject()).thenThrow(new IllegalStateException("offline"));
        try { assertThatCode(guards::prepareLockClient).doesNotThrowAnyException(); }
        finally { guards.close(); }
    }

    @Test void lateLockAfterReadinessIsReleasedWithItsOriginalOwner() {
        RedissonClient client = mock();
        RLock lock = mock();
        var pending = new CompletableFuture<Boolean>();
        when(clients.getObject()).thenReturn(client);
        when(client.getLock(startsWith("isolated:load-lock:startup:"))).thenReturn(lock);
        when(lock.tryLockAsync(eq(0L),eq(8L),eq(TimeUnit.SECONDS),anyLong()))
                .thenReturn(new CompletableFutureWrapper<>(pending));
        when(lock.unlockAsync(anyLong())).thenReturn(new CompletableFutureWrapper<>(CompletableFuture.completedFuture(null)));
        try {
            long start = System.nanoTime();
            guards.prepareLockClient();
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)).isBetween(1_490L,5_000L);
            verify(lock,never()).unlockAsync(anyLong());
            var owner = ArgumentCaptor.forClass(Long.class);
            verify(lock).tryLockAsync(eq(0L),eq(8L),eq(TimeUnit.SECONDS),owner.capture());
            pending.complete(true);
            verify(lock,timeout(1000)).unlockAsync(owner.getValue());
        } finally { guards.close(); }
    }
}
