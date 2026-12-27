package com.enjoyrent.transport;

import com.enjoyrent.rpc.v1.BusinessQuery;
import java.util.*;

/** One allowlist used at both ends. The request's oneof determines the only legal route. */
final class ReadRoutes {
    record Route(String path,Set<String> callers,Set<String> providers,int tag) {
        boolean permits(String source,String target){return callers.contains(source) && providers.contains(target);}
    }
    static final Map<String,Route> ALL;
    private static final Map<Integer,Route> BY_TAG=new HashMap<>();
    private static final Map<String,Route> routes=new HashMap<>();
    static {
        add("admin/events",Set.of("user"),Set.of("message","promotion","property","search","trade","wallet"));
        add("attribution",Set.of("trade"),Set.of("promotion"));
        add("comments/page",Set.of("message"),Set.of("promotion"));
        add("comments/visibility",Set.of("message"),Set.of("promotion"));
        add("cooperation/parties",Set.of("message"),Set.of("promotion"));
        add("files/check",Set.of("promotion","property","trade"),Set.of("user"));
        add("follows/page",Set.of("message"),Set.of("promotion"));
        add("homes/host",Set.of("message","promotion"),Set.of("property"));
        add("homes/page",Set.of("message"),Set.of("property"));
        add("homes/visibility",Set.of("message","promotion"),Set.of("property"));
        add("housing/permit",Set.of("property"),Set.of("user"));
        add("inventory/address",Set.of("trade"),Set.of("property"));
        add("inventory/homes",Set.of("promotion","search","trade"),Set.of("property"));
        add("inventory/page",Set.of("promotion","search"),Set.of("property"));
        add("inventory/status",Set.of("trade"),Set.of("property"));
        add("inventory/unit-page",Set.of("trade"),Set.of("property"));
        add("inventory/units",Set.of("promotion","trade"),Set.of("property"));
        add("moderation/posts",Set.of("trade"),Set.of("promotion"));
        add("overview",Set.of("user"),Set.of("promotion","property","trade"));
        add("portfolio",Set.of("user"),Set.of("promotion"));
        add("posts/cards",Set.of("message","trade"),Set.of("promotion"));
        add("search/boundary",Set.of("search"),Set.of("promotion","property"));
        add("search/current",Set.of("search"),Set.of("promotion"));
        add("search/posts",Set.of("search"),Set.of("promotion"));
        add("search/window",Set.of("search"),Set.of("promotion"));
        add("users/owner",Set.of("promotion","property","trade"),Set.of("user"));
        add("users/owners",Set.of("promotion","trade"),Set.of("user"));
        add("users/page",Set.of("message","promotion","trade","wallet"),Set.of("user"));
        add("wallet/postings",Set.of("trade"),Set.of("wallet"));
        add("wallet/status",Set.of("trade"),Set.of("wallet"));
        add("workspace/budget",Set.of("trade"),Set.of("wallet"));
        add("workspace/contacts",Set.of("trade"),Set.of("message"));
        add("workspace/homes",Set.of("trade"),Set.of("property"));
        add("workspace/offers",Set.of("trade"),Set.of("promotion"));
        add("workspace/options",Set.of("trade"),Set.of("property"));
        add("workspace/owned",Set.of("trade"),Set.of("property"));
        add("workspace/revenue",Set.of("promotion"),Set.of("trade"));
        ALL=Map.copyOf(routes);
        if(BY_TAG.size()!=34 || ALL.size()!=37)throw new IllegalStateException("Check IDL route count");
    }
    private static void add(String name,Set<String> sources,Set<String> targets) {
        int tag=switch(name) {
            case "workspace/budget","workspace/offers","workspace/homes" -> 0;
            default -> BusinessQuery.getDescriptor().findFieldByName(name.replace('/','_').replace('-','_')).getNumber();
        };
        String path="/internal/"+name;
        Route route=new Route(path,sources,targets,tag);
        routes.put(path,route);
        if(tag>0 && BY_TAG.put(tag,route)!=null)throw new IllegalStateException("Duplicate IDL tag");
    }
    static Route lookup(int tag){
        var r=BY_TAG.get(tag);
        if(r==null)throw new SecurityException("Unmapped operation");
        return r;
    }
    static String scope(Route r,com.google.protobuf.Message input){
        String operation="TRIPLE "+r.path();
        if(r.tag()==0)return operation;
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray());
            return operation+" "+HexFormat.of().formatHex(digest);
        } catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private ReadRoutes(){}
}
