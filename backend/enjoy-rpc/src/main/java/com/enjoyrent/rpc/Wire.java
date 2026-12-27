package com.enjoyrent.rpc;

import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor.JavaType;
import com.google.protobuf.Message;
import java.math.BigDecimal;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/**
 * Lossless mapping of the closed IDL to the existing boundary records. No URLs, type names or
 * dynamic class loading on the wire. Validate the shape before issuing an RPC, never drop fields.
 */
public final class Wire {
    private final ObjectMapper mapper;
    public Wire(ObjectMapper mapper){ this.mapper=mapper; }

    public Message encode(Message.Builder builder,Object value){
        return fill(builder, value==null?null:mapper.convertValue(value,Object.class));
    }

    public static FieldDescriptor field(Message.Builder builder,int tag){
        return Objects.requireNonNull(builder.getDescriptorForType().findFieldByNumber(tag),"Unknown field");
    }
    public void set(Message.Builder builder,int tag,Object value){
        var f=field(builder,tag);
        builder.setField(f,encode(builder.newBuilderForField(f),value));
    }

    private Message fill(Message.Builder b,Object value){
        var descriptor=b.getDescriptorForType();
        var fields=descriptor.getFields();
        if(fields.isEmpty())return b.build();
        Map<?,?> source;
        if(value instanceof Map<?,?> map)source=map;
        else if(fields.size()==1 && value!=null)source=Map.of(fields.getFirst().getJsonName(),value);
        else throw new IllegalArgumentException("Expected record "+descriptor.getFullName());
        int found=0;
        for(var f:fields){
            String key=f.getJsonName();
            if(source.containsKey(key))found++;
            Object v=source.get(key);
            if(v==null) {
                if(f.hasPresence() || f.isRepeated() && !source.containsKey(key))continue;
                throw new IllegalArgumentException("Missing field "+f.getFullName());
            }
            if(f.isMapField()){
                for(var e:((Map<?,?>)v).entrySet()){
                    var entry=b.newBuilderForField(f);
                    entry.setField(field(entry,1),Long.valueOf(e.getKey().toString()));
                    entry.setField(field(entry,2),e.getValue());
                    b.addRepeatedField(f,entry.build());
                }
            } else if(f.isRepeated()){
                for(Object item:(List<?>)v)b.addRepeatedField(f,scalar(b,f,item));
            } else b.setField(f,scalar(b,f,v));
        }
        if(found!=source.size())throw new IllegalArgumentException("Unexpected input for "+descriptor.getFullName());
        return b.build();
    }

    private Object scalar(Message.Builder b,FieldDescriptor f,Object v){
        Objects.requireNonNull(v);
        return switch(f.getJavaType()){
            case MESSAGE -> fill(b.newBuilderForField(f),v);
            case LONG -> new BigDecimal(v.toString()).longValueExact();
            case INT -> new BigDecimal(v.toString()).intValueExact();
            case FLOAT -> {
                float x=((Number)v).floatValue();
                if(!Float.isFinite(x))throw new IllegalArgumentException("Nonfinite input");
                yield x;
            }
            case DOUBLE -> {
                double x=((Number)v).doubleValue();
                if(!Double.isFinite(x))throw new IllegalArgumentException("Nonfinite input");
                yield x;
            }
            case BOOLEAN -> (Boolean)v;
            case STRING -> v instanceof Number ? new BigDecimal(v.toString()).toPlainString() : (String)v;
            default -> throw new IllegalArgumentException("Unsupported type "+f.getFullName());
        };
    }

    public Object value(Message m){
        var fields=m.getDescriptorForType().getFields();
        var out=new LinkedHashMap<String,Object>();
        for(var f:fields){
            if(f.hasPresence() && !m.hasField(f)){
                out.put(f.getJsonName(),null);
                continue;
            }
            if(f.isMapField()){
                var map=new LinkedHashMap<String,Object>();
                for(var entry:(List<?>)m.getField(f)){
                    var e=(Message)entry;
                    var d=e.getDescriptorForType();
                    map.put(e.getField(d.findFieldByNumber(1)).toString(),e.getField(d.findFieldByNumber(2)));
                }
                out.put(f.getJsonName(),map);
            }else if(f.isRepeated()){
                var list=new ArrayList<>();
                for(var entry:(List<?>)m.getField(f))list.add(domain(f,entry));
                out.put(f.getJsonName(),list);
            }else out.put(f.getJsonName(),domain(f,m.getField(f)));
        }
        if(fields.size()==1){
            String k=fields.getFirst().getJsonName();
            if(k.equals("items") || k.equals("value"))return out.get(k);
        }
        return out;
    }

    private Object domain(FieldDescriptor f,Object v){
        if(f.getJavaType()==JavaType.MESSAGE)return value((Message)v);
        if(f.getJavaType()==JavaType.STRING && Set.of("unitArea","area").contains(f.getJsonName()))return new BigDecimal((String)v);
        if((v instanceof Float x && !Float.isFinite(x)) || (v instanceof Double y && !Double.isFinite(y)))
            throw new IllegalArgumentException("Nonfinite response");
        return v;
    }

    public <T> T decode(Message m,Class<T> type){
        if(type==Void.class)return null;
        return mapper.convertValue(value(m),type);
    }
}
