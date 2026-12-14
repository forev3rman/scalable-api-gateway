package dev.kev.gateway;

import dev.kev.gateway.support.TestJwtSupport;
import dev.kev.gateway.support.TestSecurityConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Import(TestSecurityConfig.class)
class SecurityIT {

    static final DisposableServer UPSTREAM = HttpServer.create()
            .host("localhost")
            .port(0)
            .handle((req, res) -> res
                    .header("Content-Type", "application/json")
                    .sendString(Mono.just(
                            "{\"orderId\":\"abc-123\",\"status\":\"SHIPPED\",\"servedBy\":\"test-upstream\"}")))
            .bindNow();

    @Autowired
    WebTestClient client;

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.disposeNow();
    }

    @DynamicPropertySource
    static void routeProperties(DynamicPropertyRegistry registry) {
        registry.add("ORDER_STUB_URI", () -> "http://localhost:" + UPSTREAM.port());
    }

    @Test
    void missingTokenReturns401() {
        client.get()
                .uri("/api/orders/abc-123")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void invalidTokenReturns401() {
        client.get()
                .uri("/api/orders/abc-123")
                .headers(h -> h.setBearerAuth("not-a-valid-jwt"))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void expiredTokenReturns401() {
        client.get()
                .uri("/api/orders/abc-123")
                .headers(h -> h.setBearerAuth(TestJwtSupport.expiredToken()))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void validTokenRoutesToUpstream() {
        client.get()
                .uri("/api/orders/abc-123")
                .headers(h -> h.setBearerAuth(TestJwtSupport.validToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.orderId").isEqualTo("abc-123")
                .jsonPath("$.servedBy").isEqualTo("test-upstream");
    }

    @Test
    void healthEndpointIsPublic() {
        client.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus().isOk();
    }
}