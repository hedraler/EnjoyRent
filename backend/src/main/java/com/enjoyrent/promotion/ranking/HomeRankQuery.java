package com.enjoyrent.promotion.ranking;

import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
public class HomeRankQuery {
    private final NamedParameterJdbcTemplate db;
    private final ObjectMapper json;
    public HomeRankQuery(NamedParameterJdbcTemplate db, ObjectMapper json) { this.db=db; this.json=json; }

    // One current snapshot and one matching unit for a promotion. Ordinary posts have no cooperation.
    private static final String FROM = """
            FROM community_post p
            JOIN app_user author ON author.id=p.author_user_id
            LEFT JOIN cooperation c ON c.id=p.cooperation_id
            LEFT JOIN rental_unit u ON u.id=c.unit_id
            LEFT JOIN rental_property h ON h.id=u.property_id
            LEFT JOIN property_revision r ON r.property_id=h.id AND r.revision_number=h.revision_number
            LEFT JOIN JSON_TABLE(COALESCE(r.snapshot_json,JSON_OBJECT()),'$.units[*]' COLUMNS (
                unit_id BIGINT PATH '$.id', name VARCHAR(255) PATH '$.name',
                area DECIMAL(12,2) PATH '$.area', rent BIGINT PATH '$.monthlyRentFen'
            )) unit ON unit.unit_id=u.id
            """;
    private static final String ELIGIBLE = """
            p.status='PUBLIC' AND (p.cooperation_id IS NULL OR (
                c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND author.enabled=TRUE
                AND c.creator_user_id=p.author_user_id AND c.creator_user_id<>h.owner_user_id
                AND h.status='APPROVED' AND h.published=TRUE AND unit.unit_id IS NOT NULL
                AND NOT EXISTS(SELECT 1 FROM owner_profile o WHERE o.user_id=c.creator_user_id
                               AND o.verified_owner_id=h.verified_owner_id)
                AND NOT EXISTS(SELECT 1 FROM lease_intent li WHERE li.unit_id=u.id AND li.status='ACTIVE')))
            """;
    public record Entry(long id, long version, boolean eligible, double score) {}

    public Entry score(long post) {
        // A single SELECT binds count, eligibility and rank version to one consistent MySQL snapshot.
        String sql = "SELECT p.id,p.rank_version,p.created_at,(" + ELIGIBLE + ") eligible," + """
                1+(SELECT COUNT(*) FROM community_post_like l WHERE l.post_id=p.id)
                 +2*(SELECT COUNT(DISTINCT x.author_user_id) FROM community_post_comment x WHERE x.post_id=p.id AND x.deleted=FALSE)
                 +3*(SELECT COUNT(*) FROM post_favorite f WHERE f.post_id=p.id) weight
                """ + FROM + " WHERE p.id=:id";
        return db.queryForObject(sql, Map.of("id", post), (rs,n) -> {
            // log2(score) plus the same time-dependent constant for every post preserves rank at all times.
            double hours = rs.getTimestamp("created_at").getTime()/3_600_000.0;
            double score = Math.log(rs.getLong("weight"))/Math.log(2.0) + hours/72.0;
            return new Entry(post, rs.getLong("rank_version"), rs.getBoolean("eligible"), score);
        });
    }

    long count() {
        return db.queryForObject("SELECT COUNT(*) " + FROM + " WHERE " + ELIGIBLE, Map.of(), Long.class);
    }

    List<Long> newest(int offset, int size) {
        return db.queryForList("SELECT p.id " + FROM + " WHERE " + ELIGIBLE
                + " ORDER BY p.created_at DESC,p.id DESC LIMIT :size OFFSET :skip",
                Map.of("skip",offset,"size",size), Long.class);
    }

    List<Long> eligible(List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        var found = new HashSet<>(db.queryForList("SELECT p.id " + FROM + " WHERE p.id IN (:ids) AND "
                + ELIGIBLE, Map.of("ids",ids), Long.class));
        return ids.stream().filter(found::contains).toList();
    }

    List<Post> cards(List<Long> ids, long viewer) {
        if (ids.isEmpty()) return List.of();
        String sql = """
                SELECT p.*,author.username,u.id unit_id,h.id property_id,h.rental_mode,r.snapshot_json,
                       unit.name unit_name,unit.area,unit.rent,loc.province,loc.city,loc.district,
                       EXISTS(SELECT 1 FROM user_post_view pv WHERE pv.user_id=:viewer AND pv.post_id=p.id) post_viewed,
                       EXISTS(SELECT 1 FROM user_property_view hv WHERE hv.user_id=:viewer AND hv.property_id=h.id) property_viewed
                """ + FROM + " LEFT JOIN post_region loc ON loc.post_id=p.id WHERE p.id IN (:ids) AND " + ELIGIBLE;
        var cards = new HashMap<Long,Post>();
        for (Post post : db.query(sql, Map.of("ids",ids,"viewer",viewer), (rs,n) -> card(rs))) cards.put(post.id(),post);
        return ids.stream().map(cards::get).filter(Objects::nonNull).toList();
    }

    private Post card(ResultSet rs) throws SQLException {
        Long cooperation = rs.getObject("cooperation_id",Long.class);
        JsonNode input = cooperation==null ? json.createObjectNode() : json.readTree(rs.getString("snapshot_json")).path("input");
        JsonNode photos = json.readTree(rs.getString("photo_ids_json"));
        if (photos.isEmpty()) photos = input.path("photoFileIds");
        var photoIds = new ArrayList<Long>();
        photos.forEach(photo -> photoIds.add(photo.asLong()));
        return new Post(rs.getLong("id"),rs.getLong("author_user_id"),rs.getString("title"),rs.getString("body"),photoIds,
                cooperation,rs.getObject("unit_id",Long.class),rs.getObject("property_id",Long.class),cooperation!=null,
                rs.getString("status"),rs.getLong("version"),rs.getTimestamp("created_at").toInstant(),
                input.path("province").asText(Objects.toString(rs.getString("province"),"")),
                input.path("city").asText(Objects.toString(rs.getString("city"),"")),
                input.path("district").asText(Objects.toString(rs.getString("district"),"")),
                Objects.toString(rs.getString("rental_mode"),""), input.path("community").asText(""),
                Objects.toString(rs.getString("unit_name"),""),rs.getBigDecimal("area"),rs.getObject("rent",Long.class),
                rs.getBoolean("post_viewed"),rs.getBoolean("property_viewed"),rs.getString("username"));
    }
}
