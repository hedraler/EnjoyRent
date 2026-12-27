package com.enjoyrent.search;

import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 排序使用同一唯一键兜底。关键词权重精确区分总命中词数和标题命中词数。 */
final class QueryPlan {
    private QueryPlan(){}
    record Criteria(String province,String city,String district,String rentalMode,Long minRentFen,Long maxRentFen,String sort) {
        void validate(){
            if(province.length()>50 || city.length()>50 || district.length()>50
                    || !Set.of("","WHOLE","ROOM").contains(rentalMode)
                    || !Set.of("latest","rentAsc","rentDesc","relevance").contains(sort)
                    || minRentFen!=null && (minRentFen<0 || minRentFen>100000000)
                    || maxRentFen!=null && (maxRentFen<0 || maxRentFen>100000000)
                    || minRentFen!=null && maxRentFen!=null && minRentFen>maxRentFen)throw bad("筛选条件不合法");
        }
        List<Object> filters(){
            validate();
            var filters=new ArrayList<Object>();
            filters.add(term("visible",true));
            if(!province.isBlank())filters.add(term("province",province.trim()));
            if(!city.isBlank())filters.add(term("city",SearchSources.city(city)));
            if(!district.isBlank())filters.add(term("district",district.trim()));
            if(!rentalMode.isBlank())filters.add(term("mode",rentalMode));
            if(minRentFen!=null || maxRentFen!=null){
                var range=new HashMap<String,Long>();
                if(minRentFen!=null)range.put("gte",minRentFen);
                if(maxRentFen!=null)range.put("lte",maxRentFen);
                filters.add(Map.of("range",Map.of("rent",range)));
            }
            return filters;
        }
    }
    enum Order {
        latest, rentAsc, rentDesc, relevance;
        List<Object> sort() {
            var fields=new ArrayList<Object>();
            switch(this){
                case rentAsc -> fields.add(Map.of("rent","asc"));
                case rentDesc -> fields.add(Map.of("rent","desc"));
                case relevance -> fields.add(Map.of("_score","desc"));
                default -> {}
            }
            fields.add(Map.of("created","desc"));
            fields.add(Map.of("id","desc"));
            return fields;
        }
    }
    static Object term(String key,Object value){return Map.of("term",Map.of(key,value));}
    static Object literal(String field,String text){return Map.of("wildcard",Map.of(field+".literal","*"+text+"*"));}
    private static Object either(String text){return Map.of("bool",Map.of("should",List.of(
            literal("title",text),literal("body",text)),"minimum_should_match",1));}
    static Object words(String raw){
        var terms=HomeSearchTerms.parse(raw);
        if(terms.terms().isEmpty())throw bad("请输入关键词");
        var mandatory=terms.longTerms().isEmpty()?terms.terms():terms.longTerms();
        var selected=Map.of("bool",Map.of("filter",List.of(term("visible",true)),
                "should",mandatory.stream().map(QueryPlan::either).toList(),"minimum_should_match",1));
        List<Object> scores=new ArrayList<>();
        for(String t:terms.terms()){
            scores.add(Map.of("filter",either(t),"weight",101));
            scores.add(Map.of("filter",literal("title",t),"weight",1));
        }
        return Map.of("function_score",Map.of("query",selected,"score_mode","sum","boost_mode","replace","functions",scores));
    }
    static Object discovery(Criteria criteria) {
        var filters=criteria.filters();
        if(criteria.sort().equals("relevance"))throw bad("排序方式不合法");
        filters.add(term("picture",true));
        filters.add(term("promotion",true));
        return Map.of("bool",Map.of("filter",filters));
    }

    static Object candidates(Criteria criteria,String text,boolean agent) {
        var filters=criteria.filters();
        var bool=new HashMap<String,Object>();
        if(agent)filters.add(term("available",true));
        bool.put("filter",filters);
        if(text!=null && !text.isBlank()){
            if(text.length()>(agent?600:80))throw bad("搜索词过长");
            if(agent)bool.put("should",List.of(Map.of("multi_match",Map.of("query",SearchSources.normalize(text),
                    "fields",List.of("title^2","body")))));
            else filters.add(literal("title",SearchSources.normalize(text).replace("\\","\\\\")
                    .replace("*","\\*").replace("?","\\?")));
        }
        return Map.of("bool",bool);
    }
}
