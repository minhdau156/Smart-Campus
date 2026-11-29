package edu.campus.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Which status each kind of gateway error becomes. The full HTTP answers are in GatewayRoutingIT. */
class GatewayProblemHandlerTest {

    @Test
    void errorWithAStatusKeepsIt() {
        assertThat(GatewayProblemHandler.statusFor(new ResponseStatusException(HttpStatus.NOT_FOUND)))
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void refusedConnectionDeepInTheCausesIs503() {
        Throwable wrapped = new IllegalStateException("netty", new ConnectException("Connection refused"));

        assertThat(GatewayProblemHandler.statusFor(wrapped)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void timeoutIs504() {
        assertThat(GatewayProblemHandler.statusFor(new RuntimeException(new TimeoutException())))
                .isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
    }

    @Test
    void anythingElseIs500() {
        assertThat(GatewayProblemHandler.statusFor(new IllegalArgumentException("bug")))
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
