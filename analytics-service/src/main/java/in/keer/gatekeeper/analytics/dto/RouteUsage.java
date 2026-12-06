package in.keer.gatekeeper.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class RouteUsage {

    private Long organizationId;
    private String routeId;
    private long requests;
    private long errors;
    private long rateLimited;
    private double avgLatencyMs;
}