package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.ranking.HomePostEligibility;
import com.enjoyrent.promotion.ranking.HomeSearchTerms;
import java.util.List;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

/** 先确定合格候选，在数据库中按不同词计分并分页。计数复用同一条件。 */
@Mapper
public interface HomePostSearchMapper {
    String HIT = "(LOCATE(#{term},p.title)>0 OR LOCATE(#{term},p.body)>0)";
    // An ngram phrase can also match separated pairs (e.g. "wi if fi"). Check the literal long terms
    // inside the indexed candidates so a row with zero long-term hits cannot enter the list or total.
    String LONG_HIT = "<foreach collection='q.longTerms' item='term' open='(' separator=' OR ' close=')'>"
            + HIT + "</foreach>";
    String FROM = " <![CDATA[ " + HomePostEligibility.FROM + " WHERE " + HomePostEligibility.BEFORE_CUTOFF
            + "#{asOf} " + HomePostEligibility.AFTER_CUTOFF + " ]]> ";
    String TERM_PREDICATE = """
            <choose><when test="q.booleanQuery != ''">MATCH(p.title,p.body) AGAINST(#{q.booleanQuery} IN BOOLEAN MODE)
            """ + " AND " + LONG_HIT + """
              </when>
              <otherwise><foreach collection="q.terms" item="term" open="(" separator=" OR " close=")">
            """ + HIT + "</foreach></otherwise></choose>";
    String TEXT_FILTER = " AND <choose><when test='!fulltext'>(LOCATE(#{q.literal},p.title)>0 OR "
            + "LOCATE(#{q.literal},p.body)>0)</when><otherwise>" + TERM_PREDICATE + "</otherwise></choose>";
    String HIT_ORDER = "<foreach collection='q.terms' item='term' separator=' + '>" + HIT + "</foreach> DESC, ";
    String TITLE_ORDER = "<foreach collection='q.terms' item='term' separator=' + '>(LOCATE(#{term},p.title)>0)</foreach> DESC, ";
    String ORDER = " ORDER BY <if test='fulltext'>" + HIT_ORDER + TITLE_ORDER + " p.created_at DESC, </if>p.id DESC ";

    @Select("SELECT UTC_TIMESTAMP(3)")
    LocalDateTime databaseTime();

    // Original SQL is retained for the text fallback and for an immediate full-text rollback.
    @Select("<script>SELECT p.id " + FROM + TEXT_FILTER + ORDER + " LIMIT #{size} OFFSET #{offset}</script>")
    List<Long> find(@Param("q") HomeSearchTerms q, @Param("fulltext") boolean fulltext,
                    @Param("asOf") LocalDateTime asOf, @Param("size") int size, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) " + FROM + TEXT_FILTER + "</script>")
    long count(@Param("q") HomeSearchTerms q, @Param("fulltext") boolean fulltext, @Param("asOf") LocalDateTime asOf);

    String SEARCH_FROM = " <![CDATA[ " + HomePostEligibility.SEARCH_BEFORE_CUTOFF + "#{asOf} "
            + HomePostEligibility.SEARCH_AFTER_CUTOFF + " ]]> ";
    String SEARCH_TEXT = " AND " + TERM_PREDICATE;
    // With one positive term the whole-post hit count is 1 on every qualifying row.
    String SEARCH_ORDER = " ORDER BY <if test='q.terms.size() > 1'>" + HIT_ORDER + "</if>"
            + TITLE_ORDER + "p.created_at DESC, p.id DESC ";
    record CountedId(long id, long total) {}

    @Select("<script>SELECT p.id " + SEARCH_FROM + SEARCH_TEXT + SEARCH_ORDER + " LIMIT #{size} OFFSET #{offset}</script>")
    List<Long> pageIds(@Param("q") HomeSearchTerms q, @Param("asOf") LocalDateTime asOf,
                       @Param("size") int size, @Param("offset") int offset);

    @Select("<script>SELECT p.id, COUNT(*) OVER() AS total " + SEARCH_FROM + SEARCH_TEXT + SEARCH_ORDER
            + " LIMIT #{size} OFFSET #{offset}</script>")
    List<CountedId> countedPage(@Param("q") HomeSearchTerms q, @Param("asOf") LocalDateTime asOf,
                                @Param("size") int size, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) " + SEARCH_FROM + SEARCH_TEXT + "</script>")
    long exactCount(@Param("q") HomeSearchTerms q, @Param("asOf") LocalDateTime asOf);
}
