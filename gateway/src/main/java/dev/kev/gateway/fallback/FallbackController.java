package dev.kev.gateway.fallback;

import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/fallback")
public class FallbackController {

    @RequestMapping("/orders")
    public Mono<ResponseEntity> ordersFallback() {
        return Mono.just(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "5")
                .body(Map.of(
                        "fallback", true,
                        "error", "order-service-unavailable",
                        "message", "Order service circuit is open or unavailable",
                        "timestamp", Instant.now().toString()
                )));
    }

    @RequestMapping("/inventory")
    public Mono<ResponseEntity> inventoryFallback() {
        return Mono.just(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "5")
                .body(Map.of(
                        "fallback", true,
                        "error", "inventory-service-unavailable",
                        "message", "Inventory service circuit is open or unavailable",
                        "timestamp", Instant.now().toString()
                )));
    }
}