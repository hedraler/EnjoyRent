package com.enjoyrent.common.business;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import java.sql.Statement;
import java.time.Instant;
import java.util.*;

/** 业务流程的参数化SQL访问组件，负责读取关系数据和执行受事务保护的写入。SQL仅由服务端固定语句提供，业务权限、状态与金额规则由各领域服务校验。 */
@Repository @RequiredArgsConstructor
public class BusinessStore {
    private final JdbcTemplate jdbc;
    private final DatabaseDialect dialect;

    public boolean postgres(){return dialect.postgres();}
    public String sql(String mysql,String pg){return dialect.sql(mysql,pg);}

    /** 读取有界结果集，将数据库行封装为内部字段访问对象。 */
    public List<Row> list(String sql,Object... args){return jdbc.query(sql,(rs,n)->{
        Map<String,Object> values=new HashMap<>();var meta=rs.getMetaData();
        for(int i=1;i<=meta.getColumnCount();i++)values.put(meta.getColumnLabel(i).toLowerCase(Locale.ROOT),rs.getObject(i));
        return new Row(values);
    },args);}

    /** 按唯一条件读取一行，缺失返回null，多行视为调用方约束错误。 */
    public Row one(String sql,Object... args){var rows=list(sql,args);if(rows.size()>1)throw new IllegalStateException("唯一查询返回多行");return rows.isEmpty()?null:rows.getFirst();}

    /** 执行单值计数或整数聚合。 */
    public long count(String sql,Object... args){Long value=jdbc.queryForObject(sql,Long.class,args);return value==null?0:value;}

    /** 在调用方事务内执行固定写语句并返回影响行数。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public int update(String sql,Object... args){return jdbc.update(sql,args);}

    /** 插入一行并取得数据库生成的主键，失败交由业务事务回滚。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public long insert(String sql,Object... args){
        var holder=new GeneratedKeyHolder();int changed=jdbc.update(connection->{
            var statement=postgres()?connection.prepareStatement(sql,new String[]{"id"}):
                    connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<args.length;i++)statement.setObject(i+1,args[i]);return statement;
        },holder);
        if(changed!=1 || holder.getKey()==null)throw new IllegalStateException("业务记录保存失败");return holder.getKey().longValue();
    }

    /** 领域内部数据库行，提供明确的数值、时间和文本读取，不直接暴露为HTTP响应。 */
    public record Row(Map<String,Object> values){
        /** 读取可空整数标识。 */
        public Long nullable(String name){Object value=values.get(name);return value==null?null:value instanceof Boolean flag?(flag?1L:0L):((Number)value).longValue();}
        /** 读取必填整数。 */
        public long number(String name){return Objects.requireNonNull(nullable(name));}
        /** 读取可空字符串。 */
        public String text(String name){Object value=values.get(name);return value==null?null:value.toString();}
        /** 将UTC连接返回的数据库时间转换为Instant。 */
        public Instant time(String name){Object value=values.get(name);if(value==null)return null;if(value instanceof java.sql.Timestamp timestamp)return timestamp.toInstant();
            if(value instanceof java.time.OffsetDateTime offset)return offset.toInstant();
            if(value instanceof Instant instant)return instant;
            return ((java.time.LocalDateTime)value).toInstant(java.time.ZoneOffset.UTC);}
    }
}
