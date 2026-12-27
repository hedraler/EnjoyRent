package com.enjoyrent.fixture;

/** The two Java connection paths must use the exact same ephemeral Docker binding. */
public final class LocalRedis {
    private LocalRedis() {}

    public static int port() {
        return checked(System.getProperty("test.redis.port"), System.getenv("REDIS_TEST_PORT"),
                System.getenv("SPRING_DATA_REDIS_PORT"), System.getProperty("test.redis.host", "127.0.0.1"));
    }

    static int checked(String direct, String spring, String override, String host) {
        if (direct == null || !direct.matches("[1-9][0-9]{4}") || !direct.equals(spring)
                || !direct.equals(override) || !"127.0.0.1".equals(host)) {
            throw new IllegalStateException("Missing or inconsistent disposable Redis binding");
        }
        int port = Integer.parseInt(direct);
        if (port < 30000 || port > 65535) {
            throw new IllegalStateException("Test Redis requires the high loopback port assigned to its own container");
        }
        return port;
    }
}
