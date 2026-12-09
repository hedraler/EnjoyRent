package com.enjoyrent.promotion.ranking;

import static com.enjoyrent.common.business.BusinessRules.bad;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** 用户只提供文字。布尔查询的引号和词边界都由服务端生成。 */
public record HomeSearchTerms(List<String> terms, List<String> longTerms, String booleanQuery, String literal) {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final List<String> DICTIONARY = List.of(
            "地铁站", "地铁", "通勤", "合租", "整租", "短租", "主卧", "次卧", "阳台", "采光",
            "押一付三", "押一付一", "电梯", "宠物", "近郊", "公寓", "拎包入住", "独卫", "隔音",
            "厨房", "朝南", "小区", "租金", "室友", "转租", "公交");

    public static HomeSearchTerms parse(String raw) {
        if (raw.length() > 100) throw bad("搜索词过长");
        if (raw.isBlank()) return new HomeSearchTerms(List.of(), List.of(), "", "");
        var words = new LinkedHashSet<String>();
        var literal = new StringJoiner(" ");
        var runs = WORD.matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
        while (runs.find()) {
            String run = runs.group();
            literal.add(run);
            int unknown = 0;
            for (int i = 0; i < run.length();) {
                String hit = null;
                for (String term : DICTIONARY) {
                    if (run.startsWith(term, i) && (hit == null || term.length() > hit.length())) hit = term;
                }
                if (hit == null) {
                    i += Character.charCount(run.codePointAt(i));
                } else {
                    if (unknown < i) words.add(run.substring(unknown, i));
                    words.add(hit);
                    i += hit.length();
                    unknown = i;
                }
            }
            if (unknown < run.length()) words.add(run.substring(unknown));
        }
        if (words.isEmpty()) throw bad("请输入关键词");
        var longTerms = words.stream().filter(word -> word.codePointCount(0, word.length()) >= 2).toList();
        var query = new StringJoiner(" ");
        longTerms.forEach(word -> query.add("\"" + word + "\""));
        return new HomeSearchTerms(List.copyOf(words), longTerms, query.toString(), literal.toString());
    }
}
