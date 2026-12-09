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

    /** 仅在显式数据库测试中读取本机管理凭据，创建和初始化独立测试库，不输出密码。 */
    public WalletTestDatabase(String... additionalScripts) throws Exception {
        try {
            Map<String,String> env=environment();String password=env.get("MYSQL_ROOT_PASSWORD");
            if(password==null || password.isBlank())throw new IllegalStateException("资金隔离测试需要本地数据库管理凭据");
            administrator=DriverManager.getConnection(url(""),"root",password);
            requireTestName();
            try(Statement statement=administrator.createStatement()){statement.execute("CREATE DATABASE "+database+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");created=true;}
            HikariConfig config=new HikariConfig();config.setJdbcUrl(url(database));config.setUsername("root");config.setPassword(password);
            config.setMaximumPoolSize(5);config.setConnectionTimeout(3000);config.setPoolName("wallet-isolated-test");
            source=Boolean.getBoolean("test.mysql.session-app-time") ? new AppClockPool(config) : new HikariDataSource(config);
            Path root=Files.exists(Path.of("infra/sql"))?Path.of(""):Path.of("..");
            var scripts=new ArrayList<>(List.of("create_user_tables.sql","create_wallet_tables.sql"));scripts.addAll(List.of(additionalScripts));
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

    /** For time-window regression on a suspended VM, set only the borrowed test session's SQL clock. */
    private static final class AppClockPool extends HikariDataSource {
        AppClockPool(HikariConfig config) { super(config); }
        @Override public Connection getConnection() throws SQLException {
            Connection connection=super.getConnection();
            try (Statement statement=connection.createStatement()) {
                var now=java.math.BigDecimal.valueOf(System.currentTimeMillis(),3);
                statement.execute("SET SESSION timestamp="+now.toPlainString());
                return connection;
            } catch (SQLException failure) {
                connection.close();
                throw failure;
            }
        }
    }

    /** 关闭连接池后清理本次随机测试库，名称与创建标记双重校验防止误删。 */
    @Override public void close() throws Exception {
        if(source!=null)source.close();
        try {
            if(administrator!=null && created){requireTestName();try(Statement statement=administrator.createStatement()){statement.execute("DROP DATABASE "+database);}created=false;System.out.println("WALLET_ISOLATED_TEST_DATABASE_REMOVED=true");}
        }finally{if(administrator!=null)administrator.close();}
    }

    /** 限定DDL只作用于当前对象预先生成的随机测试库名称。 */
    private void requireTestName(){if(!database.matches("enjoy_rent_wallet_test_[0-9a-f]{32}"))throw new IllegalStateException("拒绝操作非测试库");}

    /** 默认经回环转发，也可通过 test.mysql.host 直连已授权的隔离测试宿主机。 */
    private String url(String name) {
        String host = System.getProperty("test.mysql.host", "127.0.0.1");
        int port = Integer.getInteger("test.mysql.port", 13306);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("非法 MySQL 测试端口");
        return "jdbc:mysql://" + host + ":" + port + "/" + name + "?sslMode=DISABLED&allowPublicKeyRetrieval=true"
                + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=3000&socketTimeout=10000";
    }

    /** 在内存读取本地管理凭据，显式进程变量优先，不将秘密写入源码或日志。 */
    private Map<String,String> environment() throws Exception {
        Map<String,String> values=new HashMap<>();Path file=Files.exists(Path.of(".env"))?Path.of(".env"):Path.of("../.env");
        if(Files.exists(file))for(String line:Files.readAllLines(file)){
            String text=line.trim();int split=text.indexOf('=');if(split<1 || text.startsWith("#"))continue;
            String key=text.substring(0,split).trim();if(!key.equals("MYSQL_ROOT_PASSWORD"))continue;
            String value=text.substring(split+1).trim();if(value.length()>=2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))))value=value.substring(1,value.length()-1);
            values.put(key,value);
        }
        if(System.getenv("MYSQL_ROOT_PASSWORD")!=null)values.put("MYSQL_ROOT_PASSWORD",System.getenv("MYSQL_ROOT_PASSWORD"));return values;
    }
}
