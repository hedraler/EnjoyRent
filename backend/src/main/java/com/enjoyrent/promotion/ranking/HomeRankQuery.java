package com.enjoyrent.promotion.ranking;

import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import static com.enjoyrent.promotion.ranking.HomePostEligibility.FROM;
import static com.enjoyrent.promotion.ranking.HomePostEligibility.ELIGIBLE;
import static com.enjoyrent.promotion.ranking.HomePostEligibility.ELIGIBLE_AT;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class HomeRankQuery {
    private final NamedParameterJdbcTemplate db;
    private final ObjectMapper json;
    public HomeRankQuery(NamedParameterJdbcTemplate db, ObjectMapper json) { this.db=db; this.json=json; }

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

    public long count(LocalDateTime asOf) {
        return db.queryForObject("SELECT COUNT(*) " + FROM + " WHERE " + ELIGIBLE_AT, Map.of("asOf",asOf), Long.class);
    }

    List<Long> newest(int offset, int size, LocalDateTime asOf) {
        return pageIds("p.created_at DESC,p.id DESC", offset, size, asOf);
    }

    /** 未启用推荐服务的部署沿用原首页 ID 倒序。 */
    public List<Long> byId(int offset, int size, LocalDateTime asOf) {
        return pageIds("p.id DESC", offset, size, asOf);
    }

    private List<Long> pageIds(String order, int offset, int size, LocalDateTime asOf) {
        return db.queryForList("SELECT p.id " + FROM + " WHERE " + ELIGIBLE_AT
                + " ORDER BY " + order + " LIMIT :size OFFSET :skip",
                Map.of("skip",offset,"size",size,"asOf",asOf), Long.class);
    }

    List<Long> eligible(List<Long> ids, LocalDateTime asOf) {
        if (ids.isEmpty()) return List.of();
        var found = new HashSet<>(db.queryForList("SELECT p.id " + FROM + " WHERE p.id IN (:ids) AND "
                + ELIGIBLE_AT, Map.of("ids",ids,"asOf",asOf), Long.class));
        return ids.stream().filter(found::contains).toList();
    }

    public List<Post> cards(List<Long> ids, long viewer, LocalDateTime asOf) {
        if (ids.isEmpty()) return List.of();
        String sql = """
                SELECT p.*,author.username,u.id unit_id,h.id property_id,h.rental_mode,r.snapshot_json,
                       unit.name unit_name,unit.area,unit.rent,loc.province,loc.city,loc.district,
                       EXISTS(SELECT 1 FROM user_post_view pv WHERE pv.user_id=:viewer AND pv.post_id=p.id) post_viewed,
                       EXISTS(SELECT 1 FROM user_property_view hv WHERE hv.user_id=:viewer AND hv.property_id=h.id) property_viewed
                """ + FROM + " LEFT JOIN post_region loc ON loc.post_id=p.id WHERE p.id IN (:ids) AND "
                + ELIGIBLE_AT;
        var cards = new HashMap<Long,Post>();
        var params = Map.of("ids",ids,"viewer",viewer,"asOf",asOf);
        for (Post post : db.query(sql, params, (rs,n) -> card(rs))) cards.put(post.id(),post);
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
