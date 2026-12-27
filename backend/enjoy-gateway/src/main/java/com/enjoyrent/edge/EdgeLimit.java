package com.enjoyrent.edge;

import com.enjoyrent.discovery.Ipv4Network;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Per-process protection. The trusted proxy must overwrite client-supplied forwarding headers. */
@Component
final class EdgeLimit {
    private record Counter(long second, AtomicInteger value) {}
    private final Cache<String,Counter> counters = Caffeine.newBuilder().maximumSize(65536)
            .expireAfterAccess(Duration.ofSeconds(10)).build();
    private final List<Ipv4Network> proxies;
    private final int ipRate;
    private final int accountRate;

    EdgeLimit(@Value("${ms.edge.proxies:}") String proxies, @Value("${ms.edge.ip-qps:500}") int ipRate,
              @Value("${ms.edge.account-route-qps:120}") int accountRate) {
        this.proxies = Ipv4Network.parse(proxies);
        if (ipRate < 1 || accountRate < 1) throw new IllegalArgumentException("Invalid request limits");
        this.ipRate = ipRate;
        this.accountRate = accountRate;
    }

    String client(InetSocketAddress peer, List<String> forwarded) {
        if (peer == null || peer.getAddress() == null) return null;
        String address = peer.getAddress().getHostAddress();
        if (!Ipv4Network.contains(proxies,address)) return address;
        if (forwarded == null || forwarded.size() != 1 || forwarded.getFirst().length() > 512) return null;
        String[] chain = forwarded.getFirst().split(",",-1);
        if (chain.length > 16) return null;
        for (int i=chain.length-1; i>=0 && Ipv4Network.contains(proxies,address); i--) {
            address = chain[i].strip();
            try { Ipv4Network.address(address); }
            catch (IllegalArgumentException invalid) { return null; }
        }
        return address;
    }

    boolean allowIp(String ip) { return allow("ip/" + ip, ipRate); }
    boolean allowAccount(long id, String route) { return allow("user/" + id + "/" + route, accountRate); }

    private boolean allow(String key, int maximum) {
        long second = System.nanoTime() / 1_000_000_000L;
        Counter bucket = counters.asMap().compute(key, (k,v) ->
                v != null && v.second() == second ? v : new Counter(second,new AtomicInteger()));
        return bucket.value().incrementAndGet() <= maximum;
    }
}
