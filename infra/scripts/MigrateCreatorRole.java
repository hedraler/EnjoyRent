import com.enjoyrent.infrastructure.migration.CreatorRoleMigration;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 本机创作者角色迁移的命令行入口。固定访问enjoy_rent，默认只检查，显式install才改名并迁移账号角色；凭据仅在内存读取，不启动后端。 */
public final class MigrateCreatorRole {
    /** 禁止实例化命令行入口。 */
    private MigrateCreatorRole(){}

    /** 检查或显式安装创作者角色迁移，旧后端须在执行install前由操作者停止。 */
    public static void main(String[] args) throws Exception {
        if(args.length>1 || (args.length==1 && !Set.of("check","install").contains(args[0])))throw new IllegalArgumentException("只接受check或install");
        boolean install=args.length==1 && args[0].equals("install");
        Map<String,String> env=environment();
        if(!env.getOrDefault("MYSQL_DATABASE","enjoy_rent").equals("enjoy_rent"))throw new IllegalStateException("拒绝操作其他数据库");
        String password=env.get("MYSQL_ROOT_PASSWORD");
        if(password==null || password.isBlank())throw new IllegalStateException("缺少本机管理凭据");
        try(Connection db=DriverManager.getConnection("jdbc:mysql://127.0.0.1:13306/enjoy_rent?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=3000&socketTimeout=10000&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true","root",password)){
            try(var stmt=db.createStatement();var row=stmt.executeQuery("SELECT GET_LOCK('enjoy_rent.creator_role_migration',0)")){row.next();if(row.getInt(1)!=1)throw new IllegalStateException("已有迁移正在执行");}
            if(install){
                String text=Files.readString(Path.of("infra/sql/migrate_creator_role.sql")).replaceAll("(?m)^\\s*--.*$","");
                CreatorRoleMigration.migrate(db,Arrays.stream(text.split(";")).map(String::trim).filter(sql->!sql.isEmpty()).toList());
            }
            System.out.println("CREATOR_ROLE_SCHEMA="+(CreatorRoleMigration.complete(db)?"VERIFIED":"MIGRATION_REQUIRED"));
            System.out.println("HTTP_SERVER_STARTED=false HISTORICAL_SNAPSHOTS_MODIFIED=false");
        }catch(SQLException error){System.err.println("DATABASE_OPERATION_FAILED SQLSTATE="+error.getSQLState()+" CODE="+error.getErrorCode());System.exit(1);}
    }

    /** 仅读取数据库名及管理密码，进程变量优先，绝不输出或写出秘密。 */
    private static Map<String,String> environment() throws Exception {
        Map<String,String> result=new HashMap<>();Set<String> keys=Set.of("MYSQL_DATABASE","MYSQL_ROOT_PASSWORD");
        for(String line:Files.readAllLines(Path.of(".env"))){String text=line.trim();int split=text.indexOf('=');if(split<1 || text.startsWith("#"))continue;String key=text.substring(0,split).trim();if(!keys.contains(key))continue;String value=text.substring(split+1).trim();if(value.length()>=2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))))value=value.substring(1,value.length()-1);result.put(key,value);}
        for(String key:keys)if(System.getenv(key)!=null)result.put(key,System.getenv(key));return result;
    }
}
