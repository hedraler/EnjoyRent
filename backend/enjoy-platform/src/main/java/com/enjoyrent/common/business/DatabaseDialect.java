package com.enjoyrent.common.business;

import java.sql.SQLException;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class DatabaseDialect {
    private final boolean postgres;
    private final String database;
    private final boolean requireTls;

    public DatabaseDialect(@Value("${spring.datasource.url}") String url,
                           @Value("${MS_ENV}") String environment,
                           @Value("${ms.service}") String service) {
        postgres=url.startsWith("jdbc:postgresql:");
        if (!postgres && !url.startsWith("jdbc:mysql:")) throw new IllegalArgumentException("Unknown database driver");
        var uri=java.net.URI.create(url.substring(5));
        database="ms_"+environment+"_"+service;
        requireTls=environment.equals("prod") || !"127.0.0.1".equals(uri.getHost());
        boolean legacyRestore=!postgres && environment.equals("exercise") &&
                ("127.0.0.1".equals(uri.getHost()) && uri.getPort()==23306) &&
                ("/ms_exercise_after_"+service).equals(uri.getPath());
        if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getRawFragment()!=null ||
                !legacyRestore && !("/"+database).equals(uri.getRawPath()))
            throw new IllegalArgumentException("Service database does not match deployment");
        if (postgres) validateParameters(uri.getRawQuery(),requireTls);
    }

    private static void validateParameters(String query,boolean requireTls) {
        var allowed=Set.of("sslmode","connectTimeout","socketTimeout","tcpKeepAlive","stringtype",
                "ApplicationName","options","sslrootcert");
        var values=new java.util.HashMap<String,String>();
        for(String item:(query==null?"":query).split("&",-1)){
            var parts=item.split("=",2);
            if(parts.length!=2 || !allowed.contains(parts[0]) || parts[1].isBlank() ||
                    values.putIfAbsent(parts[0],parts[1])!=null)
                throw new IllegalArgumentException("Unexpected or repeated PostgreSQL option");
        }
        String mode=values.get("sslmode");
        if(!"verify-full".equals(mode) && (requireTls || !"disable".equals(mode)))
            throw new IllegalArgumentException("PostgreSQL certificate verification required");
        if(values.containsKey("options") && !"-c%20TimeZone%3DUTC".equals(values.get("options")))
            throw new IllegalArgumentException("Unexpected PostgreSQL session options");
    }

    @Autowired
    void verifyRuntime(DataSource pool, @Value("${ms.search.role:writer}") String role) throws SQLException {
        if(!postgres)return;
        boolean reader="reader".equals(role);
        String user=reader?database+"_reader":database;
        try(var conn=pool.getConnection();var stmt=conn.prepareStatement("""
                SELECT current_database(), current_user, session_user,
                    r.rolsuper OR r.rolcreatedb OR r.rolcreaterole OR r.rolbypassrls OR r.rolreplication
                    OR EXISTS(SELECT 1 FROM pg_auth_members WHERE member=r.oid)
                    OR has_schema_privilege('public','CREATE')
                    OR has_table_privilege('public.operation_event','UPDATE,DELETE,TRUNCATE'),
                    EXISTS(SELECT 1 FROM pg_stat_ssl WHERE pid=pg_backend_pid() AND ssl),
                    has_table_privilege('public.operation_event','INSERT'),
                    current_setting('server_version_num')::integer
                FROM pg_roles r WHERE r.rolname=current_user
                """);var row=stmt.executeQuery()){
            if(!row.next() || !database.equals(row.getString(1)) || !user.equals(row.getString(2)) ||
                    !user.equals(row.getString(3)) || row.getBoolean(4) || requireTls && !row.getBoolean(5) ||
                    reader==row.getBoolean(6) || row.getInt(7)<180000)
                throw new IllegalStateException("PostgreSQL identity, grants, transport or version mismatch");
        }
    }

    public boolean postgres() { return postgres; }
    public String sql(String mysql, String pg) { return postgres ? pg : mysql; }
}
