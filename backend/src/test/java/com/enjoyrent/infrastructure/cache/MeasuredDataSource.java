package com.enjoyrent.infrastructure.cache;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** Counts application statement executions, excluding Hikari connection checks and JDBC transaction control. */
final class MeasuredDataSource extends DelegatingDataSource {
    final LongAdder statements = new LongAdder();
    final LongAdder propertySelects = new LongAdder();
    final AtomicLong publicationCommit = new AtomicLong();

    MeasuredDataSource(DataSource delegate) { super(delegate); }

    @Override public Connection getConnection() throws SQLException { return measure(super.getConnection()); }
    @Override public Connection getConnection(String user, String password) throws SQLException {
        return measure(super.getConnection(user, password));
    }

    private Connection measure(Connection connection) {
        boolean[] publication = {false};
        return proxy(Connection.class, (unused, method, args) -> {
            Object result = invoke(connection, method, args);
            if (result instanceof Statement statement) {
                Class<? extends Statement> type = result instanceof CallableStatement ? CallableStatement.class
                        : result instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                String preparedSql = args != null && args.length > 0 && args[0] instanceof String sql ? sql : "";
                return proxy(type, (ignored, operation, parameters) -> {
                    if (operation.getName().startsWith("execute")) {
                        statements.increment();
                        String sql = preparedSql.isEmpty() && parameters != null && parameters.length > 0 && parameters[0] instanceof String text
                                ? text : preparedSql;
                        String normalized = sql.stripLeading().toLowerCase(Locale.ROOT);
                        if (normalized.startsWith("select") && normalized.contains("from rental_property")) propertySelects.increment();
                        if (normalized.startsWith("update rental_property "))
                            publication[0] = true;
                    }
                    return invoke(statement, operation, parameters);
                });
            }
            if (method.getName().equals("commit") && publication[0]) {
                publicationCommit.set(System.nanoTime());
                publication[0] = false;
            }
            return result;
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }
}
