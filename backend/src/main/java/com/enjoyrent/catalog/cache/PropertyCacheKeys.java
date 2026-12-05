package com.enjoyrent.catalog.cache;

/** 物理前缀、版本标记和广播频道由缓存基础设施统一管理。 */
public final class PropertyCacheKeys {
    public static final String PUBLIC = "property.public";
    public static final String STATS = "property.stats";

    private PropertyCacheKeys() { }

    public static String publicContent(long id) { return PUBLIC + ":" + id; }
    public static String stats(long id) { return STATS + ":" + id; }
}
