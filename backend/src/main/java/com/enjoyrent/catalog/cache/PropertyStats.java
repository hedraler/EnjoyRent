package com.enjoyrent.catalog.cache;

/** 房源互动共享计数。每个有效回复也计入评论总数。 */
public record PropertyStats(long likes, long favorites, long comments) { }
