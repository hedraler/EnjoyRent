package com.enjoyrent.infrastructure.worker;

import com.enjoyrent.transport.ServiceDirectory;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.sql.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/** One dedicated non-pooled DB session per worker process. Session loss fences this process
 * until restart. Never return a connection holding an advisory lock to the business pool. */
@Component
@Conditional(WorkerRole.class)
public final class WorkerLease {
    private final String url, username, password, key;
    private Connection session;
    private boolean lost;

    public WorkerLease(ServiceDirectory service, @Value("${spring.datasource.url}") String url,
                       @Value("${spring.datasource.username}") String username,
                       @Value("${spring.datasource.password}") String password) {
        this.url=url;
        this.username=username;
        this.password=password;
        key="enjoy:"+service.env()+":"+service.self()+":worker";
    }

    @PostConstruct
    synchronized void acquire() throws SQLException {
        var db=DriverManager.getConnection(url,username,password);
        try {
            String sql=url.startsWith("jdbc:postgresql:")
                    ? "SELECT pg_try_advisory_lock(hashtextextended(?,0))" : "SELECT GET_LOCK(?,0)";
            try(var query=db.prepareStatement(sql)) {
                query.setString(1,key);
                try(var row=query.executeQuery()) {
                    if(!row.next() || !row.getBoolean(1))
                        throw new IllegalStateException("Background worker already running: "+key);
                }
            }
            session=db;
        } catch(RuntimeException | SQLException ex) {
            db.close();
            throw ex;
        }
    }

    public synchronized void require() {
        try {
            if (!lost && session!=null && session.isValid(1)) return;
        } catch (SQLException ignored) { /* fail closed */ }
        lost=true;
        throw new IllegalStateException("Worker database session lost. Restart required: "+key);
    }

    @PreDestroy synchronized void close() throws SQLException {
        lost=true;
        if (session!=null) session.close();
    }
}
