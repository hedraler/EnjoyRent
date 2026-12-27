package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.dto.CreatorDiscoveryContracts.Region;
import com.enjoyrent.promotion.model.CreatorDiscoveryQuery;
import com.enjoyrent.promotion.model.CreatorDiscoveryRecord.Property;
import com.enjoyrent.promotion.model.CreatorDiscoveryRecord.Unit;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 先在当前快照内筛选可申请对象，再按房源分页，避免无效对象参与计数或最低租金。 */
@Mapper
public interface CreatorDiscoveryMapper {
    String CITY = "TRIM(TRAILING '市' FROM r.snapshot_json->>'$.input.city')";
    String CITY_PG = "TRIM(TRAILING '市' FROM (r.snapshot_json #>> '{input,city}'))";
    String PAST = """
        EXISTS(SELECT 1 FROM cooperation past WHERE past.unit_id=u.id
          AND past.creator_user_id=#{q.userId} AND past.accepted_at IS NOT NULL)
        """;
    String ELIGIBLE = """
        FROM listing_card p
        JOIN listing_card r ON r.id=p.id AND r.revision_number=p.revision_number
        CROSS JOIN JSON_TABLE(r.snapshot_json, '$.units[*]' COLUMNS(
            unit_id BIGINT PATH '$.id', name VARCHAR(40) PATH '$.name',
            area DECIMAL(7,2) PATH '$.area', rent BIGINT PATH '$.monthlyRentFen')) j
        JOIN unit_card u ON u.id=j.unit_id AND u.property_id=p.id
        WHERE p.status='APPROVED' AND p.published=TRUE AND p.owner_user_id&lt;>#{q.userId}
          AND NOT EXISTS(SELECT 1 FROM owner_badge o
            WHERE o.user_id=#{q.userId} AND o.verified_owner_id=p.verified_owner_id)
          AND NOT EXISTS(SELECT 1 FROM unit_card rent WHERE rent.id=u.id AND rent.rented=TRUE)
          AND NOT EXISTS(SELECT 1 FROM cooperation c WHERE c.unit_id=u.id
            AND c.creator_user_id=#{q.userId} AND c.status IN ('ACTIVE','PENDING') AND c.expires_at>#{q.now})
        <if test="!q.includePast">AND NOT (
        """ + PAST + """
        )</if>
        """;
    String FILTER = """
        <if test="q.city != ''">AND
        """ + CITY + """
          =#{q.city}</if>
        <if test="q.district != ''">AND r.snapshot_json->>'$.input.district'=#{q.district}</if>
        <if test="q.mode != ''">AND p.rental_mode=#{q.mode}</if>
        <if test="q.minRentFen != null">AND j.rent>=#{q.minRentFen}</if>
        <if test="q.maxRentFen != null">AND j.rent&lt;=#{q.maxRentFen}</if>
        <if test="q.keyword != ''">AND (POSITION(#{q.keyword} IN r.snapshot_json->>'$.input.title')>0
          OR POSITION(#{q.keyword} IN r.snapshot_json->>'$.input.community')>0)</if>
        """;
    String FILTER_PG = """
        <if test="q.city != ''">AND
        """ + CITY_PG + """
          =#{q.city}</if>
        <if test="q.district != ''">AND (r.snapshot_json #>> '{input,district}')=#{q.district}</if>
        <if test="q.mode != ''">AND p.rental_mode=#{q.mode}</if>
        <if test="q.minRentFen != null">AND j.rent>=#{q.minRentFen}</if>
        <if test="q.maxRentFen != null">AND j.rent&lt;=#{q.maxRentFen}</if>
        <if test="q.keyword != ''">AND (POSITION(#{q.keyword} IN (r.snapshot_json #>> '{input,title}'))>0
          OR POSITION(#{q.keyword} IN (r.snapshot_json #>> '{input,community}'))>0)</if>
        """;
    String IDS = "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>";

    @Select("<script>SELECT COUNT(DISTINCT p.id) " + ELIGIBLE + FILTER + "</script>")
    @Select(databaseId="postgresql",value="<script>SELECT COUNT(DISTINCT p.id) " + ELIGIBLE + FILTER_PG + "</script>")
    long count(@Param("q") CreatorDiscoveryQuery query);

    @Select("<script>SELECT p.id " + ELIGIBLE + FILTER + """
        GROUP BY p.id,p.updated_at ORDER BY
        <choose>
          <when test="q.sort == 'rent'">MIN(j.rent) ASC,</when>
          <when test="q.sort == 'recommended'">MIN(CASE WHEN
        """ + PAST + """
          THEN 1 ELSE 0 END) ASC,</when>
        </choose>
        p.updated_at DESC,p.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    @Select(databaseId="postgresql",value="<script>SELECT p.id " + ELIGIBLE + FILTER_PG + """
        GROUP BY p.id,p.updated_at ORDER BY
        <choose>
          <when test="q.sort == 'rent'">MIN(j.rent) ASC,</when>
          <when test="q.sort == 'recommended'">MIN(CASE WHEN
        """ + PAST + """
          THEN 1 ELSE 0 END) ASC,</when>
        </choose>
        p.updated_at DESC,p.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    List<Long> ids(@Param("q") CreatorDiscoveryQuery query, int size, int offset);

    @Select("""
        <script>SELECT p.id property_id,p.rental_mode,p.updated_at,
          r.snapshot_json->>'$.input.title' title,
        """ + CITY + """
          city,r.snapshot_json->>'$.input.district' district,
          COALESCE(r.snapshot_json->>'$.input.community','') community,
          COALESCE(r.snapshot_json->>'$.input.photoFileIds','[]') photo_ids_json,
          COALESCE(NULLIF(TRIM(profile.display_name),''),a.username) owner_name
        FROM listing_card p JOIN listing_card r
          ON r.id=p.id AND r.revision_number=p.revision_number
        JOIN author_card a ON a.id=p.owner_user_id LEFT JOIN author_card profile ON profile.id=a.id
        WHERE p.id IN
        """ + IDS + "</script>")
    @Select(databaseId="postgresql",value="""
        <script>SELECT p.id property_id,p.rental_mode,p.updated_at,
          (r.snapshot_json #>> '{input,title}') title,
        """ + CITY_PG + """
          city,(r.snapshot_json #>> '{input,district}') district,
          COALESCE((r.snapshot_json #>> '{input,community}'),'') community,
          COALESCE((r.snapshot_json #>> '{input,photoFileIds}'),'[]') photo_ids_json,
          COALESCE(NULLIF(TRIM(profile.display_name),''),a.username) owner_name
        FROM listing_card p JOIN listing_card r
          ON r.id=p.id AND r.revision_number=p.revision_number
        JOIN author_card a ON a.id=p.owner_user_id LEFT JOIN author_card profile ON profile.id=a.id
        WHERE p.id IN
        """ + IDS + "</script>")
    List<Property> properties(@Param("ids") List<Long> ids);

    @Select("<script>SELECT p.id property_id,u.id unit_id,j.name,j.area,j.rent monthly_rent_fen,"
        + PAST + " previously_cooperated " + ELIGIBLE + FILTER + " AND p.id IN " + IDS + " ORDER BY p.id,u.id</script>")
    @Select(databaseId="postgresql",value="<script>SELECT p.id property_id,u.id unit_id,j.name,j.area,j.rent monthly_rent_fen,"
        + PAST + " previously_cooperated " + ELIGIBLE + FILTER_PG + " AND p.id IN " + IDS + " ORDER BY p.id,u.id</script>")
    List<Unit> units(@Param("q") CreatorDiscoveryQuery query, @Param("ids") List<Long> ids);

    @Select("<script>SELECT DISTINCT " + CITY + " city,r.snapshot_json->>'$.input.district' district "
        + ELIGIBLE + " ORDER BY city,district</script>")
    @Select(databaseId="postgresql",value="<script>SELECT DISTINCT " + CITY_PG + " city,(r.snapshot_json #>> '{input,district}') district "
        + ELIGIBLE + " ORDER BY city,district</script>")
    List<Region> regions(@Param("q") CreatorDiscoveryQuery query);
}
