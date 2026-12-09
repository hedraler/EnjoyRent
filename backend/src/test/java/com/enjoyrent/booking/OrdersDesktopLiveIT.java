package com.enjoyrent.booking;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.ContractContracts.Invite;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.ContractService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.identity.service.AuthService;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.FileService;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "app.booking.jobs-enabled=false", "app.booking.mq-enabled=false",
        "app.business-cache.mode=DIRECT", "app.cache.property-bloom.maintenance-enabled=false",
        "spring.datasource.password=isolated-test"})
@ActiveProfiles("demo")
@Import(OrdersDesktopLiveIT.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OrdersDesktopLiveIT {
    private static final String PREFIX = "enjoy-rent:orders-desktop:" + UUID.randomUUID();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    @TempDir static Path files;
    @Value("${local.server.port}") int port;
    @Autowired AuthService auth;
    @Autowired com.enjoyrent.support.SupportService chat;
    @Autowired BusinessStore db;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired FileService uploads;
    @Autowired BookingService bookings;
    @Autowired LeaseService intents;
    @Autowired ContractService contracts;
    @Autowired ObjectMapper json;
    @Autowired StringRedisTemplate redis;
    @Autowired org.springframework.beans.factory.ObjectProvider<com.enjoyrent.infrastructure.messaging.RocketMqClients> mq;
    private final String password = UUID.randomUUID() + "!A9";

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean(destroyMethod = "close") WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase("enjoy_rent_schema.sql");
        }
        @Bean(destroyMethod = "") DataSource dataSource(WalletTestDatabase database) { return database.source(); }
    }

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry env) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        for (var key : List.of(pair.getPublic(), pair.getPrivate())) {
            String type = key == pair.getPublic() ? "PUBLIC" : "PRIVATE";
            Files.writeString(files.resolve("jwt-" + type.toLowerCase(Locale.ROOT) + ".pem"),
                    "-----BEGIN " + type + " KEY-----\n" + Base64.getMimeEncoder().encodeToString(key.getEncoded())
                            + "\n-----END " + type + " KEY-----\n");
        }
        Files.write(files.resolve("owner.key"), new byte[32]);
        env.add("app.auth.key-directory", files::toString);
        env.add("app.owner.identity-key-file", () -> files.resolve("owner.key").toString());
        env.add("app.files.storage-root", () -> files.resolve("uploads").toString());
        env.add("app.auth.redis-namespace", () -> PREFIX);
        env.add("app.coupons.redis-prefix", () -> PREFIX + ":coupons:");
        env.add("app.business-cache.redis-prefix", () -> PREFIX + ":cache:");
    }

    @AfterEach void cleanup() {
        try (var keys = redis.scan(ScanOptions.scanOptions().match(PREFIX + ":*").count(100).build())) {
            while (keys.hasNext()) redis.delete(keys.next());
        }
    }

    long insert(String sql, Object... args) {
        return transactions.execute(status -> db.insert(sql, args));
    }

    record Home(long propertyId, long unitId, String community, String name) {}

    long photograph(long owner, String filename, FilePurpose purpose) throws Exception {
        byte[] content = Files.readAllBytes(Path.of("../docs/designs/creator-workspace-assets", filename));
        return uploads.upload(new MockMultipartFile("file", filename, "image/jpeg", content),
                purpose, new FileActor(owner, false)).id();
    }

    Home home(long owner, long identity, String community, String name, long photo) {
        var details = new UnitDetails("南向", "朝南的独立整套，客厅采光充足。", List.of(photo),
                FacilityUse.PRIVATE, FacilityUse.PRIVATE, true, FacilityUse.PRIVATE);
        var input = new UnitInput("WHOLE", name, new BigDecimal("62.4"), 318000, details);
        return home(owner, identity, community, RentalMode.WHOLE, List.of(input), photo);
    }

    Home home(long owner, long identity, String community, RentalMode mode, List<UnitInput> inputs, long photo) {
        long property = insert("""
                INSERT INTO rental_property(owner_user_id, verified_owner_id, rental_mode, address_key, status, published)
                VALUES(?, ?, ?, SHA2(UUID(),256), 'APPROVED', TRUE)
                """, owner, identity, mode.name());
        var units = new ArrayList<UnitView>();
        for (UnitInput input : inputs) {
            long id = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,?)", property, input.code());
            units.add(new UnitView(id, input.code(), input.name(), input.area(), input.monthlyRentFen(), input.details()));
        }
        UnitView first = units.getFirst();
        var write = new Write(mode, community + " · " + first.name(), "杭州市", "西湖区", community,
                "文新街道" + community + " 3 幢 201 室", mode == RentalMode.WHOLE ? "近地铁的整套住房" : "近地铁的分间住房",
                null, List.of(photo), inputs, "浙江省");
        var snapshot = new Snapshot(write, units);
        jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)", property, json.writeValueAsString(snapshot));
        return new Home(property, first.id(), community, first.name());
    }

    Booking accept(Home home, Instant visit, BusinessActor tenant, BusinessActor owner) {
        Booking request = bookings.create(new Create(home.unitId(), visit, UUID.randomUUID()), tenant);
        return bookings.accept(request.id(), new Action(request.version(), "房东已确认此次预约接待的时间"), owner);
    }

    Booking arrive(Home home, BusinessActor tenant, BusinessActor owner) {
        Booking accepted = accept(home, Instant.now().plusSeconds(7200), tenant, owner);
        Booking paid = bookings.pay(accepted.id(), tenant);
        // Bring only this fixture visit into the verification window so the real code can be redeemed now.
        jdbc.update("UPDATE booking SET starts_at=? WHERE id=?", Timestamp.from(Instant.now()), paid.id());
        return bookings.verify(paid.id(), new Verify(paid.version(), bookings.code(paid.id(), tenant).code()), owner);
    }

    /** 房东发布、租客领券与选券付款使用真实浏览器和隔离的数据库及 Redis。 */
    @Test void couponsFromPublicationToFirstRent() throws Exception {
        assertThat(mq.getIfAvailable()).isNull();
        new CouponBrowserScenario(this).verify();
    }

    @Test void scopedChatThroughHttpWebSocketAndBrowser() throws Exception {
        new ScopedChatScenario(this).verify();
    }

    /** 从房东意向页验证两个独立候选快照及交集，复用随机库和真实文件。 */
    @Test void ownerFiltersIntentsInDesktopBrowser() throws Exception {
        new OwnerIntentFilterScenario(this).verify();
    }

    @Test void tenantProcessesOrdersInDesktopBrowser() throws Exception {
        String ownerName = "home_" + UUID.randomUUID().toString().substring(0, 8);
        String tenantName = "visit_" + UUID.randomUUID().toString().substring(0, 8);
        long ownerId = auth.register(new RegisterRequest(ownerName, password)).id();
        long tenantId = auth.register(new RegisterRequest(tenantName, password)).id();
        jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')", ownerId);
        var owner = new BusinessActor(ownerId, Set.of("ROLE_TENANT", "ROLE_OWNER"));
        var tenant = new BusinessActor(tenantId, Set.of("ROLE_TENANT"));
        long identity = insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'验收房东')");
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", ownerId, identity);
        long bedroom = photograph(ownerId, "bedroom.jpg", FilePurpose.PUBLIC_IMAGE);
        long livingRoom = photograph(ownerId, "living-room.jpg", FilePurpose.PUBLIC_IMAGE);
        long interior = photograph(ownerId, "interior.jpg", FilePurpose.PUBLIC_IMAGE);
        var day = LocalDate.now(ZONE).plusDays(1);
        var morning = home(ownerId, identity, "晴川里", "东庭一居", bedroom);
        var afternoon = home(ownerId, identity, "栖湖公寓", "南向两居", livingRoom);
        var vacant = home(ownerId, identity, "松月庭", "沿河一居", interior);
        var accepted = accept(morning, day.atTime(10, 0).atZone(ZONE).toInstant(), tenant, owner);
        var later = accept(afternoon, day.atTime(16, 30).atZone(ZONE).toInstant(), tenant, owner);
        var paid = bookings.pay(later.id(), tenant);
        var onlineHome = home(ownerId, identity, "枫桥里", "露台两居", livingRoom);
        var offlineHome = home(ownerId, identity, "花溪坊", "朝南一居", bedroom);
        var arrived = arrive(onlineHome, tenant, owner);
        var contract = contracts.invite(arrived.id(), new Invite(arrived.version(), day, 3, 1, 318000), owner);
        var visit = arrive(offlineHome, tenant, owner);
        var offline = intents.create(visit.id(), new Action(visit.version(), "双方已商定线下办理租赁确认"), owner);
        long proof = photograph(ownerId, "interior.jpg", FilePurpose.LEASE_EVIDENCE);
        intents.confirm(offline.id(), new Confirm(offline.version(), true, true, List.of(proof)), owner);
        long notice = insert("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'看房预约有新进度','BOOKING',?)", tenantId, accepted.id());
        Map<String,Object> data = Map.of("accepted", accepted, "paid", paid, "vacant", vacant,
                "contract", contract, "offline", offline, "visitDay", day.toString(), "notice", notice);
        Path log = files.resolve("orders-browser.log");
        var builder = new ProcessBuilder("node", "frontend-user/e2e/orders-live.mjs", String.valueOf(port))
                .directory(Path.of("..").toRealPath().toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("ORDERS_FIXTURE", json.writeValueAsString(data));
        builder.environment().put("ORDERS_USERNAME", tenantName);
        builder.environment().put("ORDERS_PASSWORD", password);
        builder.environment().put("ORDERS_OWNER", ownerName);
        var child = builder.start();
        try {
            assertThat(child.waitFor(180, TimeUnit.SECONDS)).as("browser finished").isTrue();
            String output = Files.readString(log);
            System.out.print(output);
            assertThat(child.exitValue()).as("desktop browser output: %s", output).isZero();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }
}
