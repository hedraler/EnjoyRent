package com.enjoyrent.promotion.ranking;

/** 首页推荐、回退和搜索使用同一份当前展示资格。 */
public final class HomePostEligibility {
    private HomePostEligibility() {}

    // One current snapshot and one matching unit for a promotion. Ordinary posts have no cooperation.
    public static final String FROM = """
            FROM community_post p
            JOIN author_card author ON author.id=p.author_user_id
            LEFT JOIN cooperation c ON c.id=p.cooperation_id
            LEFT JOIN unit_card u ON u.id=c.unit_id
            LEFT JOIN listing_card h ON h.id=u.property_id
            LEFT JOIN listing_card r ON r.id=h.id AND r.revision_number=h.revision_number
            LEFT JOIN JSON_TABLE(COALESCE(r.snapshot_json,'{}'),'$.units[*]' COLUMNS (
                unit_id BIGINT PATH '$.id', name VARCHAR(255) PATH '$.name',
                area DECIMAL(12,2) PATH '$.area', rent BIGINT PATH '$.monthlyRentFen'
            )) unit ON unit.unit_id=u.id
            """;
    private static final String OPEN_COOPERATION = "c.status='ACTIVE' AND author.enabled=TRUE AND c.expires_at > ";
    private static final String PUBLIC_PROPERTY = """
                AND c.creator_user_id=p.author_user_id AND c.creator_user_id<>h.owner_user_id
                AND h.status='APPROVED' AND h.published=TRUE
            """;
    private static final String DIFFERENT_OWNER = """
                AND NOT EXISTS(SELECT 1 FROM owner_badge o WHERE o.user_id=c.creator_user_id
                               AND o.verified_owner_id=h.verified_owner_id)
            """;
    public static final String BEFORE_CUTOFF = "p.status='PUBLIC' AND author.enabled=TRUE AND (p.cooperation_id IS NULL OR (" + OPEN_COOPERATION;
    public static final String AFTER_CUTOFF = PUBLIC_PROPERTY + " AND unit.unit_id IS NOT NULL " + DIFFERENT_OWNER + """
                AND NOT EXISTS(SELECT 1 FROM unit_card rent WHERE rent.id=u.id AND rent.rented=TRUE)))
            """;
    public static final String ELIGIBLE = BEFORE_CUTOFF + "CURRENT_TIMESTAMP(3) " + AFTER_CUTOFF;
    public static final String ELIGIBLE_AT = BEFORE_CUTOFF + ":asOf " + AFTER_CUTOFF;
}
