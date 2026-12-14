package dev.kev.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoutingIT {

    // Static initializer: runs before Spring loads the context, so the port
    // is available when @DynamicPropertySource resolves ORDER_STUB_URI.
    static final DisposableServer UPSTREAM = HttpServer.create()
            .host("localhost")
            .port(0)
            .handle((req, res) -> res
                    .header("Content-Type", "application/json")
                    .sendString(Mono.just(
                            "{\"orderId\":\"abc-123\",\"status\":\"SHIPPED\",\"servedBy\":\"test-upstream\"}")))
            .bindNow();

    private final WebTestClient client;

    RoutingIT(WebTestClient client) {
        this.client = client;
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.disposeNow();
    }

    @DynamicPropertySource
    static void routeProperties(DynamicPropertyRegistry registry) {
        registry.add("ORDER_STUB_URI", () -> "http://localhost:" + UPSTREAM.port());
    }

    @Test
    @DisplayName("known route proxies to the upstream and returns its body")
    void knownRouteProxies() {
        client.get().uri("/api/orders/abc-123")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.orderId").isEqualTo("abc-123")
                .jsonPath("$.servedBy").isEqualTo("test-upstream");
    }

    @Test
    @DisplayName("unknown path returns 404, not a gateway error")
    void unknownPathReturns404() {
        client.get().uri("/api/does-not-exist")
                .exchange()
                .expectStatus().isNotFound();
    }
}