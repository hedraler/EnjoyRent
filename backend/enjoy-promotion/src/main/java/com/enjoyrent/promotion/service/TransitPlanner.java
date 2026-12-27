package com.enjoyrent.promotion.service;

import com.enjoyrent.promotion.dto.CommuteContracts.*;
import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

import static com.enjoyrent.promotion.service.TransitHttp.Operation.*;

/** Coordinates exist only during one request. Both time and details come from one complete itinerary. */
final class TransitPlanner {
    private static final Pattern DIRECTION=Pattern.compile("^(.+?)[(（][^()（）]*--([^()（）]+)[)）]$");
    private static final Pattern POINT=Pattern.compile("1(?:19|20|21)\\.\\d{1,8},(?:29|30|31)\\.\\d{1,8}");
    private final TransitHttp http;
    TransitPlanner(TransitHttp http){this.http=http;}

    record Spot(Choice choice, String point) {
        @Override public String toString(){return "[public POI]";}
    }

    private static boolean publicName(String name){
        return name!=null && name.matches("[\\p{IsHan}A-Za-z0-9()（）·-]{2,26}")
                && !name.matches(".*(单元|门牌|小区房|家住|住址|地址|号楼|弄堂|幢|栋|(?:路|街|巷|村|弄|小区|花园|公寓)[〇零一二两三四五六七八九十百千0-9-]+(?:号(?!线)|楼|层|室|栋|幢)|[0-9]+[室楼号弄]|\\d{6,}).*");
    }

    List<Spot> lookup(Query query,boolean residence) {
        if(!publicName(query.name()) || query.district()==null
                || !query.district().matches("(?:[\\p{IsHan}]{1,6}区)?"))return List.of();
        var doc=http.read(PLACE,Map.of("region","330100","city_limit","true","page_size","25",
                "keywords",query.name(),"show_fields","navi"));
        Map<String,Spot> matches=new LinkedHashMap<>();
        for(var poi:doc.path("pois")){
            String id=poi.path("id").asString("");
            String name=poi.path("name").asString("");
            String district=poi.path("adname").asString("");
            String type=poi.path("typecode").asString("");
            if(!"杭州市".equals(poi.path("cityname").asString("")) || !name.equals(query.name())
                    || !id.matches("[A-Za-z0-9]{5,32}") || !district.matches("[\\p{IsHan}]{1,6}区")
                    || !query.district().isEmpty() && !district.equals(query.district()))continue;
            if(residence && !type.startsWith("1203"))continue;
            // Public destinations only. Never accept domestic addresses or residential door numbers.
            if(!residence && (!type.matches("[0-9]{6}") || type.startsWith("1203") ||
                    type.startsWith("19") && !name.endsWith("门")))continue;
            String point=residence?poi.path("navi").path("entr_location").asString(""):poi.path("location").asString("");
            // A missing location must not turn two different exact matches into a false unique match.
            matches.put(id,new Spot(new Choice(id,name,district),POINT.matcher(point).matches()?point:null));
        }
        return List.copyOf(matches.values());
    }


    /** No retained provider data. All constraints refer to one complete itinerary. */
    static boolean fitsLegs(Route route, Request input) {
        if (input.maxTransfers() != null && route.transfers() > input.maxTransfers()) return false;
        if (input.maxWalkMeters() != null
                && (route.meters() == null || route.meters() > input.maxWalkMeters())) return false;
        if (input.maxWalkSeconds() != null) {
            long seconds = 0;
            boolean measured = false;
            for (var leg : route.legs()) {
                if (!"walk".equals(leg.mode())) continue;
                if (leg.seconds() == null) return false;
                measured = true;
                seconds += leg.seconds();
            }
            if (!measured && !Integer.valueOf(0).equals(route.meters())) return false;
            if (seconds > input.maxWalkSeconds()) return false;
        }
        if (!input.metro() && input.metroLine() == null) return true;
        for (var leg : route.legs()) {
            if (!"metro".equals(leg.mode())) continue;
            if (input.metroLine() == null) return true;
            if (leg.line() != null && leg.line().matches(
                    "(?:(?:杭州)?(?:地铁|轨道交通))?" + input.metroLine() + "号线(?:[（(].*[）)])?")) {
                return true;
            }
        }
        return false;
    }

    // The provider accepts at most six fractional digits in the route request.
    // Never log, persist, or return this coordinate to a tenant or the chat model.
    private static String transitPoint(String point) {
        if (!POINT.matcher(point).matches()) throw new IllegalArgumentException("invalid POI");
        String[] pair = point.split(",");
        for (int i = 0; i < pair.length; i++) {
            if (pair[i].length() - pair[i].indexOf('.') - 1 > 6) {
                pair[i] = new java.math.BigDecimal(pair[i])
                        .setScale(6, java.math.RoundingMode.HALF_UP).toPlainString();
            }
        }
        return String.join(",", pair);
    }

    Route transit(String origin,String destination,Request input){
        String strategy=switch(input.strategy()) {
            case "walk" -> "3";
            case "changes" -> "2";
            case "subway" -> "7";
            default -> "8";
        };
        var doc=http.read(TRANSIT,Map.of("origin",transitPoint(origin),"destination",transitPoint(destination),"city1","0571",
                "city2","0571","date",input.day().toString(),"time",input.departure().replace(':','-'),
                "strategy",strategy,"show_fields","cost,navi","AlternativeRoute","3"));
        List<Route> candidates=new ArrayList<>();
        for(var t:doc.path("route").path("transits")){
            var route=parse(t);
            if(route==null || !fitsLegs(route,input))continue;
            candidates.add(route);
        }
        Comparator<Route> fastest=Comparator.comparingInt(Route::seconds);
        Comparator<Route> order=switch(input.strategy()){
            case "walk" -> Comparator.comparingInt((Route r) -> r.meters()==null?Integer.MAX_VALUE:r.meters()).thenComparing(fastest);
            case "changes" -> Comparator.comparingInt(Route::transfers).thenComparing(fastest);
            default -> fastest;
        };
        // Apply hard conditions before soft route preferences. Keep an
        // authentic over-limit option if no itinerary meets the time cap,
        // so the caller can distinguish a miss from an unknown route.
        if (input.limitSeconds() != null) {
            order = Comparator.comparing((Route r) -> r.seconds() > input.limitSeconds()).thenComparing(order);
        }
        return candidates.stream().min(order).orElse(null);
    }

    static Route parse(JsonNode route) {
        Integer total=seconds(route);
        if(total==null || total<=0 || total>86400)return null;
        List<Leg> legs=new ArrayList<>();
        int rides=0;
        for(var segment:route.path("segments")){
            int start=legs.size();
            if(!segment.path("railway").isEmpty() || !segment.path("taxi").isEmpty()
                    || !segment.path("bicycling").isEmpty())return null;
            var walk=segment.path("walking");
            if(walk.isObject() && !walk.isEmpty()){
                var meters=number(walk.path("distance"));
                var seconds=seconds(walk);
                if(meters==null && seconds==null)return null;
                legs.add(new Leg("walk",seconds,meters,null,null,null,null,null));
            }
            var lines=segment.path("bus").path("buslines");
            // Parallel bus alternatives are not sequential transfers. Skip ambiguous plans.
            if(lines.size()>1)return null;
            for(var bus:lines){
                String label=clean(bus.path("name")),board=clean(bus.path("departure_stop").path("name")),
                        alight=clean(bus.path("arrival_stop").path("name"));
                if(label==null || board==null || alight==null)return null;
                String mode=bus.path("type").asString("").contains("地铁")?"metro":"bus";
                String direction=clean(bus.path("direction"));
                var match=DIRECTION.matcher(label);
                if(match.matches()){
                    label=match.group(1);
                    if(direction==null)direction=match.group(2);
                }
                var via=number(bus.path("via_num"));
                legs.add(new Leg(mode,seconds(bus),number(bus.path("distance")),label,direction,board,alight,
                        via==null?null:via+1));
                rides++;
            }
            if(start==legs.size() || legs.size()>24)return null;
        }
        return rides==0?null:new Route(total,number(route.path("walking_distance")),rides-1,List.copyOf(legs));
    }
    private static Integer seconds(JsonNode node){return number(node.path("cost").path("duration"));}
    private static Integer number(JsonNode field){
        String value=field.asString("");
        return value.matches("\\d{1,6}")?Integer.valueOf(value):null;
    }
    private static String clean(JsonNode field){
        String value=field.asString("").strip();
        return value.isEmpty() || value.length()>90 || value.matches("(?s).*[<>\\p{Cntrl}].*") ? null : value;
    }
}
