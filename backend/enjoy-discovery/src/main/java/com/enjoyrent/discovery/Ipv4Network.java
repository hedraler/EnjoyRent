package com.enjoyrent.discovery;

import java.util.Arrays;
import java.util.List;

/** Numeric CIDRs only. Registry metadata and forwarding headers cannot trigger DNS lookups. */
public record Ipv4Network(int prefix, int mask) {
    public static List<Ipv4Network> parse(String value) {
        if (value.isBlank()) return List.of();
        return Arrays.stream(value.split(",", -1)).map(String::strip).map(cidr -> {
            var parts = cidr.split("/", -1);
            if (parts.length != 2) throw new IllegalArgumentException("Expected an IPv4 CIDR");
            int bits = Integer.parseInt(parts[1]);
            if (bits < 1 || bits > 32) throw new IllegalArgumentException("Invalid network mask");
            int mask = -1 << (32 - bits);
            return new Ipv4Network(address(parts[0]) & mask, mask);
        }).toList();
    }

    public static boolean contains(List<Ipv4Network> networks, String host) {
        if (host == null || networks.isEmpty()) return false;
        try {
            int ip = address(host);
            return networks.stream().anyMatch(n -> (ip & n.mask) == n.prefix);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static int address(String host) {
        var octets = host.split("\\.", -1);
        if (octets.length != 4) throw new IllegalArgumentException("Expected IPv4");
        int ip = 0;
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3 || octet.length() > 1 && octet.startsWith("0")
                    || !octet.chars().allMatch(c -> c >= '0' && c <= '9'))
                throw new IllegalArgumentException("Invalid IP address");
            int value = Integer.parseInt(octet);
            if (value > 255) throw new IllegalArgumentException("Invalid IPv4 octet");
            ip = (ip << 8) | value;
        }
        return ip;
    }
}
