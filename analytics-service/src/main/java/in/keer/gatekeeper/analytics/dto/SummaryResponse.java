package in.keer.gatekeeper.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;
import java.util.Map;

@Getter
@AllArgsConstructor
public class SummaryResponse {

    private int hours;
    private long totalRequests;
    private long successCount;          // status below 400
    private long clientErrorCount;      // 4xx
    private long serverErrorCount;      // 5xx
    private long rateLimitedCount;
    private double errorRatePercent;    // 4xx + 5xx as a share of all requests
    private double avgLatencyMs;
    private long p95LatencyMs;
    private Map<String, Long> outcomes;
    private List<RouteUsage> routes;
}