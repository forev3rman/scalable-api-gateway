package dev.kev.gateway.filter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class OutcomeMetricsFilter implements GlobalFilter, Ordered {

    private static final String CACHED_ROUTE_ID_ATTR = OutcomeMetricsFilter.class.getName() + ".routeId";

    private final MeterRegistry meterRegistry;

    public OutcomeMetricsFilter(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String resolvedRouteId = resolveRouteId(exchange);
        if (!"unknown".equals(resolvedRouteId)) {
            exchange.getAttributes().put(CACHED_ROUTE_ID_ATTR, resolvedRouteId);
        }

        return chain.filter(exchange).doFinally(signalType -> {
            String routeId = resolveRouteId(exchange);
            if ("unknown".equals(routeId)) {
                Object cached = exchange.getAttribute(CACHED_ROUTE_ID_ATTR);
                if (cached instanceof String cachedId && !cachedId.isBlank()) {
                    routeId = cachedId;
                }
            }

            HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
            int status = statusCode != null ? statusCode.value() : 0;

            if (status == 429) {
                Counter.builder("gateway.outcome")
                        .tag("routeId", routeId)
                        .tag("outcome", "rate_limited")
                        .register(meterRegistry)
                        .increment();
            } else if (status == 503) {
                Counter.builder("gateway.outcome")
                        .tag("routeId", routeId)
                        .tag("outcome", "fallback")
                        .register(meterRegistry)
                        .increment();
            }
        });
    }

    private String resolveRouteId(ServerWebExchange exchange) {
        Object routeAttr = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (routeAttr instanceof Route route) {
            return route.getId();
        }
        Object predicateRouteAttr = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_PREDICATE_ROUTE_ATTR);
        if (predicateRouteAttr instanceof Route route) {
            return route.getId();
        }
        if (predicateRouteAttr != null) {
            return predicateRouteAttr.toString();
        }
        return "unknown";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}