package dev.kev.gateway;

import dev.kev.gateway.support.TestJwtSupport;
import dev.kev.gateway.support.TestSecurityConfig;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.gateway.server.webflux.routes[0].id=order-route-it",
            "spring.cloud.gateway.server.webflux.routes[0].uri=${ORDER_STUB_URI}",
            "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/api/orders/**",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0].name=RequestRateLimiter",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0].args.key-resolver=#{@ipKeyResolver}",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0].args.redis-rate-limiter.replenishRate=2",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0].args.redis-rate-limiter.burstCapacity=5",
            "spring.cloud.gateway.server.webflux.routes[0].filters[0].args.redis-rate-limiter.requestedTokens=1"
        })
@Import(TestSecurityConfig.class)
class DistributedRateLimiterIT {

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static final DisposableServer UPSTREAM = HttpServer.create()
            .host("localhost")
            .port(0)
            .handle((req, res) -> res
                    .header("Content-Type", "application/json")
                    .sendString(Mono.just("{\"ok\":true}")))
            .bindNow();

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("ORDER_STUB_URI", () -> "http://localhost:" + UPSTREAM.port());
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.disposeNow();
    }

    @Test
    void singleReplicaAdmitsOnlyBurstCapacity() {
        int allowed = fire(10);
        assertThat(allowed).isLessThanOrEqualTo(5);
    }

    @Test
    void consecutiveBurstsDrainSharedRedisBucket() {
        int first = fire(5);
        int second = fire(5);
        assertThat(second).isLessThan(first);
    }

    private int fire(int count) {
        AtomicInteger ok = new AtomicInteger();
        WebClient client = WebClient.create("http://localhost:" + port);
        String token = TestJwtSupport.validToken();

        List<Integer> statuses = Flux.range(0, count)
                .flatMap(i -> client.get()
                        .uri("/api/orders/it-check")
                        .headers(h -> h.setBearerAuth(token))
                        .exchangeToMono(resp -> Mono.just(resp.statusCode().value())))
                .collectList()
                .block(Duration.ofSeconds(10));

        if (statuses != null) {
            for (int status : statuses) {
                if (status == 200) {
                    ok.incrementAndGet();
                }
            }
        }
        return ok.get();
    }
}