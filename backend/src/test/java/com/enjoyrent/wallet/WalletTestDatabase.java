package com.enjoyrent.wallet;

import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 数据库集成测试共享的隔离资源，负责创建随机独立库并按测试范围装入正式SQL。文件、房源和资金工作流均可复用；关闭时只清理严格匹配本次随机名称的库，不改写业务库或绕过账本保护删除生产流水。 */
public final class WalletTestDatabase implements AutoCloseable {
    private final String database="enjoy_rent_wallet_test_"+UUID.randomUUID().toString().replace("-","");
    private Connection administrator;
    private HikariDataSource source;
    private boolean created;

    /** 仅用已授权随机测试库前缀的测试账号，不能代用业务账号或 root。 */
    public WalletTestDatabase(String... additionalScripts) throws Exception {
        try {
            Map<String,String> env=environment();
            String user=env.get("MYSQL_TEST_USER"), password=env.get("MYSQL_TEST_PASSWORD");
            if(user==null || user.isBlank() || "root".equalsIgnoreCase(user) || user.equalsIgnoreCase(env.get("MYSQL_USER"))
                    || password==null || password.isBlank()) {
                throw new IllegalStateException("需要独立 MYSQL_TEST_USER 与 MYSQL_TEST_PASSWORD，请先执行 Init-Database.ps1");
            }
            administrator=DriverManager.getConnection(url(""),user,password);
            requireTestName();
            try(Statement statement=administrator.createStatement()){statement.execute("CREATE DATABASE "+database+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");created=true;}
            HikariConfig config=new HikariConfig();config.setJdbcUrl(url(database));config.setUsername(user);config.setPassword(password);
            config.setMaximumPoolSize(5);config.setConnectionTimeout(3000);config.setPoolName("wallet-isolated-test");
            // 测试池由外层用例持有，可跨越多个 Tomcat 节点。补连接线程不能继承首个 HTTP 请求的类加载器或线程上下文。
            config.setThreadFactory(Thread.ofPlatform().name("wallet-isolated-pool-",0).daemon(true)
                    .inheritInheritableThreadLocals(false).factory());
            source=new HikariDataSource(config);
            Path root=Files.exists(Path.of("infra/sql"))?Path.of(""):Path.of("..");
            var scripts=new ArrayList<>(List.of("create_user_tables.sql","create_wallet_tables.sql"));
            var requested=List.of(additionalScripts);
            // 汇总脚本使用 IF NOT EXISTS，不能给已经创建的旧钱包补齐结算约束和平台账户。
            if(requested.contains("enjoy_rent_schema.sql") && !requested.contains("extend_wallet_for_rewards.sql"))
                scripts.add("extend_wallet_for_rewards.sql");
            scripts.addAll(requested);
            for(String script:scripts){
                String sql=Files.readString(root.resolve("infra/sql").resolve(script)).replaceAll("(?m)^\\s*--.*$","");
                try(Connection connection=source.getConnection();Statement statement=connection.createStatement()){
                    for(String part:sql.split(";"))if(!part.isBlank())statement.execute(part);
                }
            }
        }catch(Exception exception){close();throw exception;}
    }

    /** 取得已初始化的隔离数据源供真实Mapper与事务管理器使用。 */
    public HikariDataSource source(){return source;}

    /** 关闭连接池后清理本次随机测试库，名称与创建标记双重校验防止误删。 */
    @Override public void close() throws Exception {
        if(source!=null)source.close();
        try {
            if(administrator!=null && created){requireTestName();try(Statement statement=administrator.createStatement()){statement.execute("DROP DATABASE "+database);}created=false;System.out.println("WALLET_ISOLATED_TEST_DATABASE_REMOVED=true");}
        }finally{if(administrator!=null)administrator.close();}
    }

    /** 限定DDL只作用于当前对象预先生成的随机测试库名称。 */
    private void requireTestName(){if(!database.matches("enjoy_rent_wallet_test_[0-9a-f]{32}"))throw new IllegalStateException("拒绝操作非测试库");}

    /** 随机库测试只连接 Windows 回环地址，不向外发送本机凭据。 */
    private String url(String name) {
        String host = System.getProperty("test.mysql.host", "127.0.0.1");
        if (!Set.of("127.0.0.1", "localhost").contains(host)) throw new IllegalArgumentException("数据库测试仅限本机");
        int port = Integer.getInteger("test.mysql.port", 13306);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("非法 MySQL 测试端口");
        // 只有创建/销毁随机库的管理连接不指定库。Docker Desktop 清理全文索引可能超过业务查询的 10 秒上限。
        int socketTimeoutMs = name.isEmpty() ? 120_000 : 10_000;
        return "jdbc:mysql://" + host + ":" + port + "/" + name + "?sslMode=DISABLED&allowPublicKeyRetrieval=true"
                + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=3000&socketTimeout=" + socketTimeoutMs;
    }

    /** 在内存读取本地管理凭据，显式进程变量优先，不将秘密写入源码或日志。 */
    private Map<String,String> environment() throws Exception {
        var keys=Set.of("MYSQL_TEST_USER","MYSQL_TEST_PASSWORD","MYSQL_USER");
        Map<String,String> values=new HashMap<>();Path file=Files.exists(Path.of(".env"))?Path.of(".env"):Path.of("../.env");
        if(Files.exists(file))for(String line:Files.readAllLines(file)){
            String text=line.trim();int split=text.indexOf('=');if(split<1 || text.startsWith("#"))continue;
            String key=text.substring(0,split).trim();if(!keys.contains(key))continue;
            String value=text.substring(split+1).trim();if(value.length()>=2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))))value=value.substring(1,value.length()-1);
            values.put(key,value);
        }
        for(String key:keys)if(System.getenv(key)!=null)values.put(key,System.getenv(key));
        return values;
    }
}
