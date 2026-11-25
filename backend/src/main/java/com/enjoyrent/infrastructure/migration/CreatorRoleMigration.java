package com.enjoyrent.infrastructure.migration;

import java.sql.*;
import java.util.*;

/** 创作者角色的显式结构迁移组件，不注册为应用启动任务。支持从旧结构继续迁移，验证表关系、资金摘要及历史来源快照保留，既有新结构重复执行只校验。 */
public final class CreatorRoleMigration {
    /** 禁止实例化仅提供显式迁移操作的组件。 */
    private CreatorRoleMigration(){}

    /** 将固定本机业务库或随机隔离测试库迁移到创作者命名，调用方须确保旧后端已停止。DDL按步骤提交，中断后可在同一合法结构上续跑。 */
    public static void migrate(Connection db,List<String> sql) throws SQLException {
        String catalog=db.getCatalog();
        if(catalog==null || !(catalog.equals("enjoy_rent") || catalog.matches("enjoy_rent_wallet_test_[0-9a-f]{32}")))throw new SQLException("拒绝操作非目标库");
        if(sql.size()!=8 || !sql.getFirst().equals("SET SESSION time_zone = '+00:00'"))throw new SQLException("非预期迁移脚本");
        validate(db);
        Map<String,String> before=snapshot(db);
        execute(db,sql.get(0));
        if(table(db,"promoter_profile"))execute(db,sql.get(1));
        if(column(db,"cooperation","promoter_user_id"))execute(db,sql.get(2));
        if(column(db,"reward_claim","promoter_user_id"))execute(db,sql.get(3));
        if(number(db,"SELECT COUNT(*) FROM user_role WHERE role='PROMOTER'")>0 || !finalRoleConstraint(db)){
            for(int i=4;i<8;i++)execute(db,sql.get(i));
        }
        verify(db);
        if(!before.equals(snapshot(db)))throw new SQLException("迁移后业务摘要不一致，停止切换并保留现场");
    }

    /** 只读核对旧、新或中间结构，遇到同名并存及不完整结构立即拒绝，避免覆盖资料。 */
    public static void validate(Connection db) throws SQLException {
        if(table(db,"promoter_profile")==table(db,"creator_profile"))throw new SQLException("创作者档案表缺失或新旧并存");
        for(String name:List.of("cooperation","reward_claim"))if(column(db,name,"promoter_user_id")==column(db,name,"creator_user_id"))throw new SQLException("参与者字段缺失或新旧并存："+name);
        if(column(db,"cooperation","promoter_user_id")!=column(db,"cooperation","active_promoter") || column(db,"cooperation","creator_user_id")!=column(db,"cooperation","active_creator"))throw new SQLException("合作生成列与参与者字段不一致");
        if(number(db,"SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='cooperation' AND constraint_name='cooperation_chk_1' AND constraint_type='CHECK'")!=1)throw new SQLException("合作约束不是预期结构");
        if(number(db,"SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='user_role' AND constraint_name='ck_user_role_role' AND constraint_type='CHECK'")!=1)throw new SQLException("角色约束不是预期结构");
    }

    /** 校验迁移终态和创作者生成列，确保旧角色无法继续写入。 */
    public static void verify(Connection db) throws SQLException {
        validate(db);
        if(table(db,"promoter_profile") || column(db,"cooperation","promoter_user_id") || column(db,"reward_claim","promoter_user_id"))throw new SQLException("创作者表字段改名尚未完成");
        if(!finalRoleConstraint(db))throw new SQLException("创作者角色约束尚未完成");
        if(number(db,"SELECT COUNT(*) FROM user_role WHERE role='PROMOTER'")!=0)throw new SQLException("旧角色记录尚未迁移完成");
        if(number(db,"SELECT COUNT(*) FROM cooperation WHERE NOT(active_creator <=> CASE WHEN status IN ('PENDING','ACTIVE') THEN creator_user_id ELSE NULL END)")!=0)throw new SQLException("合作生成列校验失败");
    }

    /** 输出纯状态，不读取或回传账号凭据与用户资料。 */
    public static boolean complete(Connection db) throws SQLException {
        validate(db);
        return table(db,"creator_profile") && column(db,"cooperation","creator_user_id") && column(db,"reward_claim","creator_user_id") && finalRoleConstraint(db) && number(db,"SELECT COUNT(*) FROM user_role WHERE role='PROMOTER'")==0;
    }

    /** 对主键、参与人、金额和来源做不含敏感内容的摘要，允许两个同义角色合并为一条关系。 */
    private static Map<String,String> snapshot(Connection db) throws SQLException {
        Map<String,String> result=new TreeMap<>();
        String profile=table(db,"creator_profile")?"creator_profile":"promoter_profile";
        result.put("profile",scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(user_id),0),':',COALESCE(SUM(CRC32(CONCAT_WS('|',user_id,display_name,bio,rules_version,created_at))),0)) FROM "+profile));
        for(String name:List.of("cooperation","reward_claim")){
            String creator=column(db,name,"creator_user_id")?"creator_user_id":"promoter_user_id";
            String money=name.equals("cooperation")?"arrival_fen,deal_fen":"gross_fen,fee_fen,net_fen";
            result.put(name,scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(id),0),':',COALESCE(SUM(CRC32(CONCAT_WS('|',id,owner_user_id,"+creator+","+money+",status))),0)) FROM "+name));
        }
        for(String name:List.of("booking","lease_intent"))result.put(name,scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(CRC32(COALESCE(source_json,'null'))),0)) FROM "+name));
        result.put("roles",scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(user_id),0)) FROM (SELECT DISTINCT user_id FROM user_role WHERE role IN ('PROMOTER','CREATOR')) people"));
        result.put("otherRoles",scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(CRC32(CONCAT_WS('|',user_id,role,created_at))),0)) FROM user_role WHERE role NOT IN ('PROMOTER','CREATOR')"));
        for(String name:List.of("wallet_transaction","wallet_entry","wallet_reservation","promotion_touch"))result.put(name,scalar(db,"SELECT CONCAT(COUNT(*),':',COALESCE(SUM(id),0)) FROM "+name));
        return result;
    }

    /** 检查最终角色约束是否只包含新的创作者名称。 */
    private static boolean finalRoleConstraint(Connection db) throws SQLException {
        String clause=scalar(db,"SELECT check_clause FROM information_schema.check_constraints WHERE constraint_schema=DATABASE() AND constraint_name='ck_user_role_role'").toUpperCase(Locale.ROOT);
        // INFORMATION_SCHEMA可能为字符串字面量保留反斜杠转义，按完整角色词匹配兼容两种元数据表示。
        return java.util.regex.Pattern.compile("\\bCREATOR\\b").matcher(clause).find() && !java.util.regex.Pattern.compile("\\bPROMOTER\\b").matcher(clause).find();
    }

    /** 按元数据确认关系表存在，表名只来自本组件固定常量。 */
    private static boolean table(Connection db,String name) throws SQLException {
        try(var stmt=db.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?")){stmt.setString(1,name);try(var row=stmt.executeQuery()){row.next();return row.getLong(1)==1;}}
    }

    /** 按元数据确认字段存在，不读取业务字段值。 */
    private static boolean column(Connection db,String table,String name) throws SQLException {
        try(var stmt=db.prepareStatement("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? AND column_name=?")){stmt.setString(1,table);stmt.setString(2,name);try(var row=stmt.executeQuery()){row.next();return row.getLong(1)==1;}}
    }

    /** 执行显式迁移中的固定语句；不输出SQL、凭据或历史内容。 */
    private static void execute(Connection db,String sql) throws SQLException {try(var stmt=db.createStatement()){stmt.execute(sql);}}

    /** 读取计数结果以判断迁移状态。 */
    private static long number(Connection db,String sql) throws SQLException {return Long.parseLong(scalar(db,sql));}

    /** 读取单个非空文本摘要，查询不到预期结构时拒绝继续。 */
    private static String scalar(Connection db,String sql) throws SQLException {try(var stmt=db.createStatement();var row=stmt.executeQuery(sql)){if(!row.next())throw new SQLException("缺少迁移校验数据");return row.getString(1);}}
}
