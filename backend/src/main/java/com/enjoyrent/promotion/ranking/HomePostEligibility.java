package com.enjoyrent.promotion.ranking;

/** 首页推荐、回退和搜索使用同一份当前展示资格。 */
public final class HomePostEligibility {
    private HomePostEligibility() {}

    // One current snapshot and one matching unit for a promotion. Ordinary posts have no cooperation.
    public static final String FROM = """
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
    private static final String OPEN_COOPERATION = "c.status='ACTIVE' AND author.enabled=TRUE AND c.expires_at > ";
    private static final String PUBLIC_PROPERTY = """
                AND c.creator_user_id=p.author_user_id AND c.creator_user_id<>h.owner_user_id
                AND h.status='APPROVED' AND h.published=TRUE
            """;
    private static final String DIFFERENT_OWNER = """
                AND NOT EXISTS(SELECT 1 FROM owner_profile o WHERE o.user_id=c.creator_user_id
                               AND o.verified_owner_id=h.verified_owner_id)
            """;
    public static final String BEFORE_CUTOFF = "p.status='PUBLIC' AND (p.cooperation_id IS NULL OR (" + OPEN_COOPERATION;
    public static final String AFTER_CUTOFF = PUBLIC_PROPERTY + " AND unit.unit_id IS NOT NULL " + DIFFERENT_OWNER + """
                AND NOT EXISTS(SELECT 1 FROM lease_intent li WHERE li.unit_id=u.id AND li.status='ACTIVE')))
            """;
    // community_post.author_user_id has a foreign key. Ordinary posts need no promotion joins.
    public static final String SEARCH_BEFORE_CUTOFF = """
            FROM community_post p WHERE p.status='PUBLIC' AND (p.cooperation_id IS NULL OR EXISTS (
              SELECT 1 FROM cooperation c
              JOIN app_user author ON author.id=c.creator_user_id
              JOIN rental_unit u ON u.id=c.unit_id
              JOIN rental_property h ON h.id=u.property_id
              JOIN property_revision r ON r.property_id=h.id AND r.revision_number=h.revision_number
              WHERE c.id=p.cooperation_id AND
            """ + OPEN_COOPERATION;
    // active_unit also covers DRAFT, REVIEW and DISPUTED, so keep the explicit ACTIVE condition.
    public static final String SEARCH_AFTER_CUTOFF = PUBLIC_PROPERTY + DIFFERENT_OWNER + """
                AND NOT EXISTS (SELECT 1 FROM lease_intent li WHERE li.active_unit=u.id AND li.status='ACTIVE')
                AND EXISTS (SELECT 1 FROM JSON_TABLE(r.snapshot_json,'$.units[*]'
                            COLUMNS(unit_id BIGINT PATH '$.id')) unit WHERE unit.unit_id=u.id)))
            """;
    static final String ELIGIBLE = BEFORE_CUTOFF + "UTC_TIMESTAMP(3) " + AFTER_CUTOFF;
    static final String ELIGIBLE_AT = BEFORE_CUTOFF + ":asOf " + AFTER_CUTOFF;
}
