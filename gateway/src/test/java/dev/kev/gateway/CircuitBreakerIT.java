package dev.kev.gateway;

import dev.kev.gateway.support.TestJwtSupport;
import dev.kev.gateway.support.TestSecurityConfig;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestSecurityConfig.class)
class CircuitBreakerIT {

    private static final AtomicBoolean SHOULD_FAIL = new AtomicBoolean(false);

    private static final DisposableServer UPSTREAM = HttpServer.create()
            .host("localhost")
            .port(0)
            .handle((req, res) -> {
                if (SHOULD_FAIL.get()) {
                    return res.status(HttpStatus.INTERNAL_SERVER_ERROR.value())
                            .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                            .sendString(Mono.just("{\"error\":\"upstream-boom\"}"));
                }
                return res.status(HttpStatus.OK.value())
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .sendString(Mono.just("{\"orderId\":\"abc-123\",\"status\":\"OK\"}"));
            })
            .bindNow();

    @LocalServerPort
    private int port;

    private WebTestClient webTestClient;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("ORDER_STUB_URI", () -> "http://localhost:" + UPSTREAM.port());
    }

    @AfterAll
    static void tearDown() {
        UPSTREAM.disposeNow();
    }

    @BeforeEach
    void setUp() {
        SHOULD_FAIL.set(false);
        this.webTestClient = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void circuitOpensReturnsFallbackThenRecoversToClosed() throws Exception {
        String token = TestJwtSupport.validToken();

        // 1. Baseline CLOSED -> 200
        webTestClient.get()
                .uri("/api/orders/abc-123")
                .headers(h -> h.setBearerAuth(token))
                .exchange()
                .expectStatus().isOk();

        // 2. Inject failures until orderServiceCB trips OPEN (minimum-number-of-calls=4, threshold=50%)
        SHOULD_FAIL.set(true);
        for (int i = 0; i < 6; i++) {
            webTestClient.get()
                    .uri("/api/orders/abc-123")
                    .headers(h -> h.setBearerAuth(token))
                    .exchange()
                    .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                    .expectHeader().exists("Retry-After")
                    .expectBody()
                    .jsonPath("$.fallback").isEqualTo(true);
        }

        // 3. Wait past wait-duration-in-open-state (5s) and recover via HALF-OPEN probes
        Thread.sleep(Duration.ofSeconds(6).toMillis());
        SHOULD_FAIL.set(false);

        for (int i = 0; i < 3; i++) {
            webTestClient.get()
                    .uri("/api/orders/abc-123")
                    .headers(h -> h.setBearerAuth(token))
                    .exchange()
                    .expectStatus().isOk();
        }
    }
}