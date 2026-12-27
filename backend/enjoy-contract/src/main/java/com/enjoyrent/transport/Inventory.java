package com.enjoyrent.transport;

import java.time.Instant;
import java.util.List;

/** 版本化的公开快照。snapshot 仅含房源、房间展示字段，不含材料、详细地址及审核内容。 */
public final class Inventory {
    private Inventory() {}
    public record Listing(long id,long owner,Long ownerRef,long version,int revision,boolean visible,
                          String rentalMode,String snapshot,List<Long> units,List<Long> occupied,Instant updated) {}
    /** 一个房源事务内的单元游标和当前展示版本。已撤回的单元仍占用游标位置。 */
    public record UnitPage(List<Long> ids, List<Listing> homes) {
        public UnitPage {
            ids=List.copyOf(ids);
            homes=List.copyOf(homes);
            if(ids.size()>250 || homes.size()>ids.size())throw new IllegalArgumentException("快照超出范围");
            long previous=0;
            var missing=new java.util.HashSet<Long>();
            for(long id:ids){
                if(id<=previous)throw new IllegalArgumentException("单元游标乱序");
                missing.add(id);
                previous=id;
            }
            var homesSeen=new java.util.HashSet<Long>();
            var unitsSeen=new java.util.HashSet<Long>();
            for(var home:homes){
                if(home.id()<=0 || !homesSeen.add(home.id()))throw new IllegalArgumentException("房源编号无效");
                boolean matched=false;
                for(long unit:home.units()){
                    if(unit<=0 || !unitsSeen.add(unit))throw new IllegalArgumentException("单元归属冲突");
                    if(missing.remove(unit))matched=true;
                }
                if(!matched)throw new IllegalArgumentException("房源与分页不符");
            }
            if(!missing.isEmpty())throw new IllegalArgumentException("单元快照不全");
        }
    }
    public record Lookup(String operation){}
    public record Address(String address){}
    public record Order(String operation,long unit,long actor,String purpose,long version) {}
    public record Result(String operation,String phase,long unit,long actor,String purpose,long version) {}
    public record Finish(String operation,boolean commit,Instant until,long sequence) {}
}
