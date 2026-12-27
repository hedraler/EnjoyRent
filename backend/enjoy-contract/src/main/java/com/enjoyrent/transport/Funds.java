package com.enjoyrent.transport;

import java.time.Instant;

/** 仅限交易服务与推广钱包之间。金额和可用、冻结的变化量均为整数分。 */
public final class Funds {
    private Funds(){}
    public enum Action { RESERVE, RELEASE, SETTLE, REVERSE }
    public record Command(String key,Action action,long owner,long creator,long reservation,
                          String purpose,long amount,long fee) {
        public static Command reserve(String key,long owner,String purpose,long amount){
            return new Command(key,Action.RESERVE,owner,0,0,purpose,amount,0);
        }
        public static Command release(long owner,long reservation){
            return new Command("RELEASE_"+reservation,Action.RELEASE,owner,0,reservation,null,0,0);
        }
    }
    public record Receipt(String key,String state,Long reservation){}
    public record Posting(long id,long user,String kind,String businessType,String businessKey,
                          long availableDelta,long frozenDelta,Instant at) {}
}
