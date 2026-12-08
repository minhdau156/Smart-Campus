package edu.campus.gateway;

import io.netty.util.NetUtil;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Rate-limit key = the client's IP address. X-Forwarded-For is read only when the direct peer is a
 * trusted proxy; from anyone else the header is ignored, so a client cannot pick its own key.
 */
final class TrustedProxyIpKeyResolver implements KeyResolver {

    static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final String UNKNOWN_CLIENT = "unknown";

    private final List<IpRange> trustedProxies;

    TrustedProxyIpKeyResolver(List<String> trustedProxyRanges) {
        this.trustedProxies = trustedProxyRanges.stream().map(IpRange::parse).toList();
    }

    @Override
    public Mono<String> resolve(ServerWebExchange exchange) {
        return Mono.just(clientIp(exchange.getRequest()));
    }

    private String clientIp(ServerHttpRequest request) {
        InetSocketAddress peer = request.getRemoteAddress();
        if (peer == null || peer.getAddress() == null) {
            return UNKNOWN_CLIENT;
        }
        String peerIp = peer.getAddress().getHostAddress();
        if (!isTrusted(peerIp)) {
            return peerIp;
        }
        return clientFromForwardedFor(request.getHeaders().getValuesAsList(FORWARDED_FOR), peerIp);
    }

    // Each proxy appends the address it received from, so the rightmost untrusted hop is the
    // first address that our own proxies saw. Everything left of it was written by the client.
    private String clientFromForwardedFor(List<String> hops, String peerIp) {
        List<String> addresses = hops.stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::trim)
                .filter(address -> !address.isEmpty())
                .toList();
        for (int i = addresses.size() - 1; i >= 0; i--) {
            if (!isTrusted(addresses.get(i))) {
                return addresses.get(i);
            }
        }
        return addresses.isEmpty() ? peerIp : addresses.getFirst();
    }

    private boolean isTrusted(String ip) {
        byte[] address = NetUtil.createByteArrayFromIpAddressString(ip);
        return address != null && trustedProxies.stream().anyMatch(range -> range.contains(address));
    }

    /** An IP range in CIDR form, e.g. 10.0.0.0/8; a plain address means exactly that address. */
    private record IpRange(List<Byte> network, int prefixLength) {

        static IpRange parse(String cidr) {
            String[] parts = cidr.trim().split("/", 2);
            // NetUtil parses only IP literals, so a host name never triggers a DNS lookup.
            byte[] network = NetUtil.createByteArrayFromIpAddressString(parts[0]);
            int maxPrefix = network == null ? 0 : network.length * 8;
            int prefix = parts.length == 2 ? parsePrefix(parts[1]) : maxPrefix;
            if (network == null || prefix < 0 || prefix > maxPrefix) {
                throw new IllegalArgumentException("Trusted proxy range '" + cidr
                        + "' is not an IP address or CIDR range like 10.0.0.0/8 or ::1/128");
            }
            return new IpRange(toList(network), prefix);
        }

        boolean contains(byte[] address) {
            if (address.length != network.size()) {
                return false;
            }
            for (int bit = 0; bit < prefixLength; bit++) {
                if (bitAt(address[bit / 8], bit) != bitAt(network.get(bit / 8), bit)) {
                    return false;
                }
            }
            return true;
        }

        private static int bitAt(byte value, int bit) {
            return (value >> (7 - bit % 8)) & 1;
        }

        private static int parsePrefix(String prefix) {
            try {
                return Integer.parseInt(prefix);
            } catch (NumberFormatException notANumber) {
                return -1;
            }
        }

        private static List<Byte> toList(byte[] bytes) {
            Byte[] boxed = new Byte[bytes.length];
            Arrays.setAll(boxed, i -> bytes[i]);
            return List.of(boxed);
        }
    }
}
