package dev.kev.gateway.config;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

@Configuration
public class RateLimiterConfig {

    @Bean
    public KeyResolver ipKeyResolver() {
        return exchange -> {
            if (exchange.getRequest().getRemoteAddress() == null) {
                return Mono.just("unknown");
            }
            return Mono.just(exchange.getRequest()
                    .getRemoteAddress()
                    .getAddress()
                    .getHostAddress());
        };
    }

    @Bean
    public KeyResolver userKeyResolver() {
        return exchange -> exchange.getPrincipal()
                .map(principal -> "user:" + principal.getName())
                .switchIfEmpty(Mono.just("anonymous"));
    }

    @Bean
    public RedisRateLimiter redisRateLimiter() {
        // replenishRate = tokens/sec, burstCapacity = bucket size, requestedTokens = cost per request
        return new RedisRateLimiter(10, 20, 1);
    }
}