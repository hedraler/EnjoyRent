package com.enjoyrent.fixture;

/** Only the microservice lab. These endpoints never fall back to a running legacy stack. */
public final class LocalBroker {
    private LocalBroker() {}
    public static final String NAMESERVER = "127.0.0.1:19876";
    public static final String ADDRESS = "127.0.0.1:20911";
    public static final String BROKER_NAME = "er-ms-261218";
    public static final String CLUSTER = "ErMs261218";
}
