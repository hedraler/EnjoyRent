package com.enjoyrent.wallet;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.dto.CreatorDiscoveryContracts.*;
import com.enjoyrent.promotion.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 使用随机独立 MySQL 库验证真实 JSON_TABLE、当前版本资格和本人范围，每个用例回滚。 */
@SpringJUnitConfig({WorkflowPersistenceIT.Config.class,CreatorDiscoveryService.class})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class CreatorDiscoveryPersistenceIT {
    @Autowired DataSource source;
    @Autowired CreatorDiscoveryService discovery;
    @Autowired CooperationService cooperations;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("promotionFactory") SqlSessionFactory mapperFactory;
    JdbcTemplate jdbc;
    BusinessActor creator, owner, other;
    long verified, property, first, second;

    @BeforeEach void setup() {
        jdbc=new JdbcTemplate(source); creator=user("CREATOR"); owner=user("OWNER"); other=user("CREATOR");
        verified=insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'虚构产权人')",UUID.randomUUID().toString().replace("-","")+"0".repeat(32));
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",owner.userId(),verified);
        property=property("梧桐公寓",180000,220000);
        var units=jdbc.queryForList("SELECT id FROM rental_unit WHERE property_id=? ORDER BY id",Long.class,property);
        first=units.get(0); second=units.get(1);
    }

    @Test void rawPropertiesAreGroupedAndBudgetFiltersUnitsBeforePagination() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM community_post",Long.class)).isZero();
        var value=discovery.find(creator,"杭州市","西湖区","ROOM",200000L,400000L,"梧桐",false,"rent",1,6);
        assertThat(value.total()).isEqualTo(1);
        assertThat(value.items().getFirst().units()).extracting(Unit::unitId).containsExactly(second);
        assertThat(value.items().getFirst().units().getFirst().monthlyRentFen()).isEqualTo(220000);
        long cheap=property("青禾小院",160000,170000);
        var page=discovery.find(creator,"杭州","西湖区","",null,null,"",false,"rent",1,1);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items().getFirst().propertyId()).isEqualTo(cheap);
        assertThat(discovery.find(creator,"杭州","西湖区","",null,null,"",false,"rent",2,1).items().getFirst().propertyId()).isEqualTo(property);
        assertThat(discovery.regions(creator,false)).containsExactly(new Region("杭州","西湖区"));
        assertThat(discovery.find(creator,"杭州","西湖区","",null,null,"公共小区",false,"recommended",1,6).total()).isEqualTo(2);
        assertThat(discovery.find(creator,"","","",null,null,"' OR 1=1 --",false,"recommended",1,6).total()).isZero();
    }

    @Test void pendingAndActiveAreScopedToCurrentCreatorAndReadDoesNotExpireRows() {
        var pending=cooperations.offer(offer(first),creator);
        assertThat(discovery.detail(creator,property,true).units()).extracting(Unit::unitId).containsExactly(second);
        assertThat(discovery.detail(other,property,false).units()).hasSize(2);
        cooperations.decide(pending.id(),new Decision(0,true,"同意测试报价"),owner);
        assertThat(discovery.detail(creator,property,true).units()).extracting(Unit::unitId).containsExactly(second);
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",pending.id());
        assertThat(discovery.detail(creator,property,false).units()).extracting(Unit::unitId).containsExactly(second);
        var historic=discovery.detail(creator,property,true).units();
        assertThat(historic).hasSize(2);
        assertThat(historic.getFirst().previouslyCooperated()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM cooperation WHERE id=?",String.class,pending.id())).isEqualTo("ACTIVE");
        var expiredPending=cooperations.offer(offer(second),creator);
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",expiredPending.id());
        assertThat(discovery.detail(creator,property,false).units()).extracting(Unit::unitId).containsExactly(second);
    }

    @Test void formerRejectedQuotesAreNotPretendedToBePastCooperations() {
        var quote=cooperations.offer(offer(first),creator);
        cooperations.decide(quote.id(),new Decision(0,false,"未接受报价"),owner);
        assertThat(discovery.detail(creator,property,false).units()).hasSize(2).allMatch(unit->!unit.previouslyCooperated());
    }

    @Test void selfSameVerifiedOwnerAndUnavailableRevisionAreExcluded() {
        var ownerCreator=new BusinessActor(owner.userId(),Set.of("ROLE_CREATOR"));
        status(404,()->discovery.detail(ownerCreator,property,true));
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",creator.userId(),verified);
        assertThat(discovery.find(creator,"","","",null,null,"",true,"recommended",1,6).total()).isZero();
        assertThat(discovery.regions(creator,true)).isEmpty();
        jdbc.update("DELETE FROM owner_profile WHERE user_id=?",creator.userId());
        jdbc.update("UPDATE rental_property SET published=FALSE,status='PENDING' WHERE id=?",property);
        status(404,()->discovery.detail(creator,property,true));
        jdbc.update("UPDATE rental_property SET published=TRUE,status='APPROVED' WHERE id=?",property);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_REMOVE(snapshot_json,'$.units[0]') WHERE property_id=?",property);
        assertThat(discovery.detail(creator,property,false).units()).extracting(Unit::unitId).containsExactly(second);
        status(409,()->cooperations.offer(offer(first),creator));
    }

    @Test void activeLeaseRemovesUnitAndNewApplicationRechecksAvailability() {
        var snapshot=jdbc.queryForObject("SELECT snapshot_json FROM property_revision WHERE property_id=?",String.class,property);
        long booking=insert("INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,starts_at,property_snapshot_json) VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3),?)",first,property,other.userId(),owner.userId(),verified,UUID.randomUUID().toString(),snapshot);
        insert("INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,status,owner_evidence_json,tenant_evidence_json,deadline) VALUES(?,?,?,?,'ACTIVE','[]','[]',UTC_TIMESTAMP(3)+INTERVAL 1 DAY)",booking,first,other.userId(),owner.userId());
        assertThat(discovery.detail(creator,property,true).units()).extracting(Unit::unitId).containsExactly(second);
        status(409,()->cooperations.offer(offer(first),creator));
        var result=cooperations.offer(offer(second),creator);
        status(404,()->discovery.detail(creator,property,true));
        assertThat(result.status()).isEqualTo("PENDING");
    }

    @Test void onlyPublicReadyPhotosAndDisplayNameAreReturnedWithoutPrivateSnapshot() {
        long photo=file("PUBLIC","PUBLIC_IMAGE"), privateFile=file("PRIVATE","LEASE_EVIDENCE");
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.input.photoFileIds',JSON_ARRAY(?,?,?)) WHERE property_id=?",photo,privateFile,photo,property);
        jdbc.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,'房东公开昵称','')",owner.userId());
        var value=discovery.detail(creator,property,false);
        assertThat(value.photoFileIds()).containsExactly(photo);
        assertThat(value.ownerName()).isEqualTo("房东公开昵称");
        assertThat(json.writeValueAsString(value)).doesNotContain("隐藏门牌","ownershipFileId","verifiedOwnerId","snapshotJson");
        jdbc.update("UPDATE file_object SET status='DELETED' WHERE id=?",photo);
        // JDBC 修改模拟下一次请求；清除当前测试事务的 MyBatis 一级缓存。
        new SqlSessionTemplate(mapperFactory).clearCache();
        assertThat(discovery.detail(creator,property,false).photoFileIds()).isEmpty();
    }

    @Test void invalidFiltersAndNonCreatorsCannotQuery() {
        status(403,()->discovery.find(owner,"","","",null,null,"",false,"recommended",1,6));
        status(400,()->discovery.find(creator,"","","",-1L,null,"",false,"recommended",1,6));
        status(400,()->discovery.find(creator,"","","",200L,100L,"",false,"recommended",1,6));
        status(400,()->discovery.find(creator,"","","INVALID",null,null,"",false,"recommended",1,6));
        status(400,()->discovery.find(creator,"","","",null,null,"",false,"SQL",1,6));
        status(400,()->discovery.find(creator,"","","",null,null,"",false,"recommended",0,6));
        status(400,()->discovery.find(creator,"","","",null,null,"x".repeat(101),false,"recommended",1,6));
    }

    private long property(String title,long low,long high) {
        long id=insert("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'ROOM',?,'APPROVED',TRUE)",owner.userId(),verified,UUID.randomUUID().toString().replace("-","")+"0".repeat(32));
        long a=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'A')",id),b=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'B')",id);
        String snapshot=json.writeValueAsString(Map.of("input",Map.of("title",title,"city","杭州市","district","西湖区","community","公共小区","photoFileIds",List.of(),"address","隐藏门牌"),"units",List.of(Map.of("id",a,"name","次卧","area",18,"monthlyRentFen",low),Map.of("id",b,"name","主卧","area",22,"monthlyRentFen",high))));
        jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)",id,snapshot);
        return id;
    }
    private BusinessActor user(String role) { long id=insert("INSERT INTO app_user(username,password_hash) VALUES(?,'test')","discovery_"+UUID.randomUUID().toString().substring(0,20)); return new BusinessActor(id,Set.of("ROLE_"+role)); }
    private Offer offer(long unit) { return new Offer(unit,2000,100000,Instant.now().plus(Duration.ofDays(30)),UUID.randomUUID()); }
    private long file(String visibility,String purpose) { return insert("INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256) VALUES(?,?,'test.jpg','image/jpeg',1,?,?,'READY',?)",owner.userId(),"test/"+UUID.randomUUID(),visibility,purpose,"0".repeat(64)); }
    private long insert(String sql,Object... args) { var key=new org.springframework.jdbc.support.GeneratedKeyHolder();jdbc.update(c->{var p=c.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p;},key);return Objects.requireNonNull(key.getKey()).longValue(); }
    private void status(int code,org.assertj.core.api.ThrowableAssert.ThrowingCallable call) { assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(code)); }
}
