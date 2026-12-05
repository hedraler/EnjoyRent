package com.enjoyrent.infrastructure.cache;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Measures first payment for distinct accepted bookings while two readers replay a fixed ID sequence. */
class PropertyPaymentLoadIT {
    @TempDir Path work;
    private static final int COUNT = 100;
    private static final int WARM = 8;
    private JdbcTemplate db;
    private long owner;
    private long tenant;
    private String token;
    private String ownerToken;

    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.group=mixed","app.business-cache.max-fallback-loads=2",
            "app.cache.property-events.enabled=false","app.business-cache.public-miss-limit-enabled=false"})
    abstract static class Config extends NodeConfig {}
    @TestPropertySource(properties={"phase1.node=payer", "app.business-cache.mode=TWO_LEVEL"})
    static class Payer extends Config {}
    @TestPropertySource(properties={"phase1.node=reader","app.business-cache.mode=DIRECT"})
    static class DirectReader extends Config {}
    @TestPropertySource(properties={"phase1.node=reader","app.business-cache.mode=TWO_LEVEL"})
    static class CacheReader extends Config {}

    @Test void payDuringMatchedPublicTraffic() throws Exception {
        files = work;
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var isolated = new WalletTestDatabase("enjoy_rent_schema.sql","migrate_property_id_gate.sql")) {
            database = isolated;
            db = new JdbcTemplate(database.source());
            try (var payer = new Node(Payer.class)) {
                try {
                    ownerToken = fixture(payer);
                    createAccount(payer);
                    try (var reader = new Node(DirectReader.class)) { run("DIRECT",payer,reader,1000); }
                    try (var reader = new Node(CacheReader.class)) { run("TWO_LEVEL",payer,reader,2000); }
                } finally {
                    try (var keysToRemove = payer.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(100).build())) {
                        while (keysToRemove.hasNext()) payer.redis.delete(keysToRemove.next());
                    }
                }
            }
        } finally { database = null; }
    }

    private void createAccount(Node payer) throws Exception {
        var credentials = Map.of("username","mixed_load_tenant","password","FixtureRent123!");
        tenant = payer.data(payer.send("/api/auth/register","POST",credentials,null),201).path("id").asLong();
        token = payer.data(payer.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
        owner = db.queryForObject("SELECT owner_user_id FROM rental_property WHERE id=42",Long.class);
    }

    void run(String scenario, Node payer, Node reader, int startId) throws Exception {
        for (int i=0; i<COUNT+WARM; i++) {
            int id = startId + i;
            Instant now = Instant.now();
            db.update("""
                    INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,address_key,status,published,version,revision_number)
                    VALUES(?,?,1,'WHOLE',SHA2(?,256),'APPROVED',1,1,1)
                    """,id,owner,"payment"+id);
            db.update("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(?,?,'WHOLE')",id,id);
            db.update("""
                    INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                    SELECT ?,1,JSON_SET(snapshot_json,'$.units[0].id',CAST(? AS UNSIGNED))
                    FROM property_revision WHERE property_id=42 AND revision_number=1
                    """,id,id);
            db.update("""
                    INSERT INTO booking(id,unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,
                                        request_id,starts_at,status,payment_deadline,property_snapshot_json)
                    SELECT ?,?,?,?, ?,1,UUID(),?,'ACCEPTED',?,snapshot_json FROM property_revision WHERE property_id=?
                    """,id,id,id,tenant,owner,Timestamp.from(now.plus(Duration.ofDays(1))),
                    Timestamp.from(now.plus(Duration.ofMinutes(15))),id);
        }
        var latencies = new long[COUNT];
        var reads = new long[COUNT*4];
        long sql = 0;
        Map<String,Long> baseline = Map.of();
        boolean changePublication = Boolean.getBoolean("test.payment.publication");
        try (var workers = Executors.newFixedThreadPool(3)) {
            for (int i=0; i<COUNT+WARM; i++) {
                if (i == WARM) {
                    sql = reader.sql.propertySelects.sum();
                    baseline = reader.cache.metrics();
                }
                var first = workers.submit(() -> readPair(reader,10,20));
                var second = workers.submit(() -> readPair(reader,42,1000000));
                Future<?> publication = null;
                if (changePublication && (i == WARM+24 || i == WARM+74)) {
                    boolean show = i == WARM+74;
                    publication = workers.submit(() -> {
                        long version = db.queryForObject("SELECT version FROM rental_property WHERE id=30",Long.class);
                        payer.data(payer.send("/api/owner/properties/30/publication","PUT",
                                Map.of("version",version,"published",show),ownerToken),200);
                        payer.data(payer.send("/api/properties/30","GET",null,null),show ? 200 : 404);
                        return null;
                    });
                }
                long begin = System.nanoTime();
                var res = payer.send("/api/demo/bookings/"+(startId+i)+"/pay","POST",Map.of(),token);
                long elapsed = System.nanoTime()-begin;
                assertThat(payer.data(res,200).path("status").asText()).isEqualTo("PAID");
                long[] one = first.get(), two = second.get();
                if (publication != null) publication.get();
                if (i >= WARM) {
                    int ix = i-WARM;
                    latencies[ix] = elapsed;
                    System.arraycopy(one,0,reads,4*ix,2);
                    System.arraycopy(two,0,reads,4*ix+2,2);
                }
            }
        }
        int ledger = db.queryForObject("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id>=? AND booking_id<? AND kind='PAY' AND amount_fen=5000",
                Integer.class,startId+WARM,startId+WARM+COUNT);
        assertThat(ledger).isEqualTo(COUNT);
        Arrays.sort(latencies);
        Arrays.sort(reads);
        var delta = new TreeMap<>(reader.cache.metrics());
        for (var e : baseline.entrySet()) delta.computeIfPresent(e.getKey(), (k,n) -> n-e.getValue());
        System.out.printf(Locale.ROOT,
                "PROPERTY_MIXED %s payments=%d pay_p95_ms=%.3f pay_p99_ms=%.3f reads=%d read_p95_ms=%.3f read_p99_ms=%.3f property_selects=%d ledger_rows=%d publication_changes=%d cache=%s%n",
                scenario, COUNT,ms(latencies[94]),ms(latencies[98]),reads.length,ms(reads[(int)Math.ceil(.95*reads.length)-1]),
                ms(reads[(int)Math.ceil(.99*reads.length)-1]),reader.sql.propertySelects.sum()-sql,ledger,changePublication ? 2 : 0,delta);
    }

    private static long[] readPair(Node reader, long first, long second) throws Exception {
        long[] result = new long[2];
        int i = 0;
        for (long id : List.of(first,second)) {
            long started = System.nanoTime();
            var response = reader.send("/api/properties/"+id,"GET",null,null);
            result[i++] = System.nanoTime()-started;
            reader.data(response,id == 1000000 ? 404 : 200);
        }
        return result;
    }
}
