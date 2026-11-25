import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 用户关注与互动通知表的显式安装工具，只允许访问本机enjoy_rent并创建三个新增关系与通知表。默认检查结构，安装时不修改既有用户、房源或历史互动；凭据只在内存读取，不启动后端。 */
public final class InstallSocialSchema {
    private static final List<String> TABLES = List.of("user_follow", "property_comment_reply", "social_notification");

    /** 阻止实例化只提供命令行入口的安装工具。 */
    private InstallSocialSchema() { }

    /** 检查固定业务库的前置结构，只有显式install参数才创建关注与通知表，重复执行只校验。 */
    public static void main(String[] args) throws Exception {
        if (args.length > 1 || (args.length == 1 && !Set.of("check", "install").contains(args[0]))) throw new IllegalArgumentException("只接受check或install");
        boolean install = args.length == 1 && args[0].equals("install");
        Map<String, String> env = environment();
        if (!env.getOrDefault("MYSQL_DATABASE", "enjoy_rent").equals("enjoy_rent")) throw new IllegalStateException("拒绝操作其他数据库");
        String password = env.get("MYSQL_ROOT_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalStateException("缺少本机管理凭据");
        try (Connection db = DriverManager.getConnection("jdbc:mysql://127.0.0.1:13306/enjoy_rent?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=3000&socketTimeout=5000&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true", "root", password)) {
            for (String prerequisite : List.of("app_user", "rental_property", "user_profile", "property_post_comment", "property_revision")) {
                if (!exists(db, prerequisite)) throw new IllegalStateException("缺少前置表：" + prerequisite);
            }
            int existing = 0;
            for (String table : TABLES) if (exists(db, table)) existing++;
            if (existing != 0 && existing != TABLES.size()) throw new IllegalStateException("检测到部分安装，拒绝自动覆盖");
            if (existing == 0 && install) {
                String script = Files.readString(Path.of("infra/sql/create_social_notification_tables.sql")).replaceAll("(?m)^\\s*--.*$", "");
                List<String> statements = Arrays.stream(script.split(";")).map(String::trim).filter(text -> !text.isEmpty()).toList();
                if (statements.size() != 4) throw new IllegalStateException("非预期的迁移语句数量");
                for (int i = 0; i < statements.size(); i++) {
                    String sql = statements.get(i);
                    if (i == 0 ? !sql.equals("SET SESSION time_zone = '+00:00'") : !sql.startsWith("CREATE TABLE " + TABLES.get(i - 1) + " (")) throw new IllegalStateException("非预期的迁移语句");
                }
                for (String sql : statements) try (Statement statement = db.createStatement()) { statement.execute(sql); }
            }
            for (String table : TABLES) {
                boolean present = exists(db, table);
                if (install && !present) throw new IllegalStateException("安装后缺少表：" + table);
                if (present) verify(db, table);
                System.out.println(table + "=" + (present ? "VERIFIED" : "MISSING"));
            }
            System.out.println("HTTP_SERVER_STARTED=false EXISTING_DATA_MODIFIED=false");
        } catch (SQLException error) {
            System.err.println("DATABASE_OPERATION_FAILED SQLSTATE=" + error.getSQLState() + " CODE=" + error.getErrorCode());
            System.exit(1);
        }
    }

    /** 以参数化元数据查询确认当前固定库中的指定表存在。 */
    private static boolean exists(Connection db, String name) throws SQLException {
        try (var statement = db.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?")) {
            statement.setString(1, name);
            try (var row = statement.executeQuery()) { row.next(); return row.getInt(1) == 1; }
        }
    }

    /** 校验已有表的必需字段，避免把同名但不兼容的结构误记为已安装。 */
    private static void verify(Connection db, String table) throws SQLException {
        Set<String> expected = switch (table) {
            case "user_follow" -> Set.of("follower_user_id", "followed_user_id", "created_at");
            case "property_comment_reply" -> Set.of("comment_id", "reply_to_comment_id");
            case "social_notification" -> Set.of("id", "recipient_user_id", "actor_user_id", "kind", "property_id", "comment_id", "read_at", "created_at");
            default -> throw new IllegalStateException("非预期表名");
        };
        Set<String> actual = new HashSet<>();
        try (var statement = db.prepareStatement("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=?")) {
            statement.setString(1, table);
            try (var rows = statement.executeQuery()) { while (rows.next()) actual.add(rows.getString(1)); }
        }
        if (!actual.containsAll(expected)) throw new IllegalStateException("表结构不兼容：" + table);
    }

    /** 仅读取固定的数据库名和管理密码字段，环境变量优先，不输出或写出秘密。 */
    private static Map<String, String> environment() throws Exception {
        Map<String, String> result = new HashMap<>();
        Set<String> keys = Set.of("MYSQL_DATABASE", "MYSQL_ROOT_PASSWORD");
        if (Files.exists(Path.of(".env"))) for (String line : Files.readAllLines(Path.of(".env"))) {
            String text = line.trim(); int split = text.indexOf('=');
            if (split < 1 || text.startsWith("#")) continue;
            String key = text.substring(0, split).trim();
            if (!keys.contains(key)) continue;
            String value = text.substring(split + 1).trim();
            if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) value = value.substring(1, value.length() - 1);
            result.put(key, value);
        }
        for (String key : keys) if (System.getenv(key) != null) result.put(key, System.getenv(key));
        return result;
    }
}
