package edu.campus.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class TrustedProxyIpKeyResolverTest {

    private static final List<String> TRUSTED = List.of("10.0.0.0/8", "192.168.1.5");

    private final TrustedProxyIpKeyResolver resolver = new TrustedProxyIpKeyResolver(TRUSTED);

    @Test
    void resolve_untrustedPeerWithForwardedFor_usesPeerAddress() {
        String key = resolve("203.0.113.9", "198.51.100.1");

        assertThat(key).isEqualTo("203.0.113.9");
    }

    @Test
    void resolve_trustedPeerWithForwardedFor_usesForwardedClient() {
        String key = resolve("10.1.2.3", "198.51.100.1");

        assertThat(key).isEqualTo("198.51.100.1");
    }

    @Test
    void resolve_trustedPeerWithProxyChain_usesRightmostUntrustedHop() {
        String key = resolve("10.1.2.3", "6.6.6.6, 198.51.100.1, 192.168.1.5");

        assertThat(key).isEqualTo("198.51.100.1");
    }

    @Test
    void resolve_trustedPeerWithoutForwardedFor_usesPeerAddress() {
        String key = resolve("10.1.2.3", null);

        assertThat(key).isEqualTo("10.1.2.3");
    }

    @Test
    void resolve_onlyTrustedHops_usesLeftmostHop() {
        String key = resolve("10.1.2.3", "10.9.9.9, 192.168.1.5");

        assertThat(key).isEqualTo("10.9.9.9");
    }

    @Test
    void resolve_noTrustedRanges_ignoresForwardedFor() {
        TrustedProxyIpKeyResolver trustsNobody = new TrustedProxyIpKeyResolver(List.of());

        String key = trustsNobody.resolve(exchange("10.1.2.3", "198.51.100.1")).block();

        assertThat(key).isEqualTo("10.1.2.3");
    }

    @Test
    void resolve_ipv6PeerInTrustedRange_usesForwardedClient() {
        TrustedProxyIpKeyResolver trustsLoopback = new TrustedProxyIpKeyResolver(List.of("::1/128"));

        String key = trustsLoopback.resolve(exchange("::1", "198.51.100.1")).block();

        assertThat(key).isEqualTo("198.51.100.1");
    }

    @Test
    void constructor_rangeIsNotAnIpAddress_throwsWithTheValue() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TrustedProxyIpKeyResolver(List.of("proxy.example.org/8")))
                .withMessageContaining("proxy.example.org/8")
                .withMessageContaining("10.0.0.0/8");
    }

    @Test
    void constructor_prefixLongerThanAddress_throwsWithTheValue() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TrustedProxyIpKeyResolver(List.of("10.0.0.0/33")))
                .withMessageContaining("10.0.0.0/33");
    }

    private String resolve(String peer, String forwardedFor) {
        return resolver.resolve(exchange(peer, forwardedFor)).block();
    }

    private static MockServerWebExchange exchange(String peer, String forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> request =
                MockServerHttpRequest.get("/api/v1/platform/ping").remoteAddress(new InetSocketAddress(peer, 40000));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return MockServerWebExchange.from(request);
    }
}
