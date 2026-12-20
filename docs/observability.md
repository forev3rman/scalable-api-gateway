## Core PromQL Queries

### Request rate per route
```promql
sum by (routeId) (rate(spring_cloud_gateway_requests_seconds_count[1m]))

histogram_quantile(
  0.95,
  sum by (le, routeId) (rate(spring_cloud_gateway_requests_seconds_bucket[5m]))
)

sum by (routeId, outcome) (rate(gateway_outcome_total[5m]))