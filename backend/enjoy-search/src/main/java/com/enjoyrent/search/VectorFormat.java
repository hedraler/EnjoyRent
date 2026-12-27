package com.enjoyrent.search;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.bad;

final class VectorFormat {
    static final String MODEL="text-embedding-v4", TEMPLATE="rent-v1";
    static final int DIM=1024;
    private VectorFormat(){}

    static String digest(String value) {
        try {
            var md=MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }

    /** Always bind the resulting string. Never interpolate vectors in a SQL statement or log. */
    static String literal(List<Float> values) {
        if(values==null || values.size()!=DIM)throw bad("向量维度无效");
        var result=new StringJoiner(",","[","]");
        double norm=0;
        for(Float value:values){
            if(value==null || !Float.isFinite(value) || Math.abs(value)>65504)throw bad("向量分量无效");
            norm+=(double)value*value;
            result.add(Float.toString(value));
        }
        if(norm<1e-20)throw bad("不支持零向量");
        return result.toString();
    }
}
