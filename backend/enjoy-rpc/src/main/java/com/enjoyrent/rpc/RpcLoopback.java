package com.enjoyrent.rpc;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Deployment policy is a family selector. A registry payload can never supply the host. */
public enum RpcLoopback {
    // Dubbo 3.3.8 ignores or rejects a 127.* bind setting. JDK 21 resolves this
    // standard IPv4-mapped literal to the single Inet4Address 127.0.0.1.
    IPV4("::ffff:127.0.0.1", "[::ffff:127.0.0.1]"),
    IPV6("::1", "[::1]");

    private final String bind;
    private final String authority;

    RpcLoopback(String bind, String authority) {
        this.bind = bind;
        this.authority = authority;
    }

    public static RpcLoopback selected() {
        return parse(System.getenv("MS_RPC_LOOPBACK"));
    }

    static RpcLoopback parse(String value) {
        return switch (value) {
            case "ipv4" -> IPV4;
            case null -> IPV6;
            case "ipv6" -> IPV6;
            default -> throw new IllegalArgumentException("Expected an RPC loopback family");
        };
    }

    String bind() {
        try {
            InetAddress actual = InetAddress.getByName(bind);
            if (!actual.isLoopbackAddress() || !actual.equals(InetAddress.getByName(authority))) {
                throw new IllegalStateException("Loopback mismatch");
            }
            return bind;
        } catch (UnknownHostException badAddress) {
            throw new IllegalStateException("Loopback unavailable", badAddress);
        }
    }

    public String authority() {
        return authority;
    }
}
