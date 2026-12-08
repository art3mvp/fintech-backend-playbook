package com.acme.invest.outbound;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * SSRF guard (A01:2025 / API7:2023) for a feature where a URL influenced by a user or partner is fetched
 * server-side, e.g. notification-service delivering webhooks to a partner-registered callback URL.
 *
 * Without it, "https://169.254.169.254/latest/meta-data/iam/security-credentials/" or
 * "http://order-service.internal/actuator/env" registered as a callback makes OUR server attack our network.
 *
 * Layers (this class is only the first):
 *  1. Allowlist scheme and host when the set of destinations is known (best). Otherwise deny private ranges.
 *  2. Resolve DNS once and connect to the resolved IP you validated, otherwise DNS rebinding swaps the IP
 *     between check and use. Disable redirects (or re-validate every hop).
 *  3. Network: egress through a proxy / security groups that cannot reach internal ranges; IMDSv2 required
 *     with hop limit 1 so a container cannot read instance credentials.
 */
public final class OutboundUrlPolicy {

    private final Set<String> allowedHosts; // empty = "any public host", for partner-registered webhooks

    public OutboundUrlPolicy(Set<String> allowedHosts) {
        this.allowedHosts = Set.copyOf(allowedHosts);
    }

    public record Validated(URI uri, InetAddress address) { }

    public Validated validate(String raw) {
        URI uri = URI.create(raw);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("only https is allowed");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("credentials in URL are not allowed"); // https://good.com@evil.internal
        }
        String host = uri.getHost();
        if (host == null) throw new IllegalArgumentException("missing host");
        host = host.toLowerCase(Locale.ROOT);
        if (!allowedHosts.isEmpty() && !allowedHosts.contains(host)) {
            throw new IllegalArgumentException("host not allowed");
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            // Every resolved address must be public; an attacker's DNS can return one public and one private IP.
            boolean anyInternal = Arrays.stream(addresses).anyMatch(OutboundUrlPolicy::isInternal);
            if (anyInternal) throw new IllegalArgumentException("destination resolves to an internal address");
            return new Validated(uri, addresses[0]); // the HTTP client must connect to THIS address (pin it)
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("unresolvable host", e);
        }
    }

    static boolean isInternal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()   // 0.0.0.0, 127/8, 169.254/16 (cloud metadata)
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {                // 10/8, 172.16/12, 192.168/16
            return true;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xFF, second = b[1] & 0xFF;
            return first == 100 && second >= 64 && second <= 127; // 100.64/10 carrier-grade NAT, used inside some VPCs
        }
        return (b[0] & 0xFE) == 0xFC; // IPv6 unique local fc00::/7
    }
}
