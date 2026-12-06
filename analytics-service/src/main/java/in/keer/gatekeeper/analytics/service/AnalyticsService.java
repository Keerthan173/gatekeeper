package in.keer.gatekeeper.analytics.service;

import in.keer.gatekeeper.analytics.dto.RouteUsage;
import in.keer.gatekeeper.analytics.dto.SummaryResponse;
import in.keer.gatekeeper.analytics.model.AccessEventDocument;
import in.keer.gatekeeper.analytics.repository.AccessEventRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AnalyticsService {

    private final AccessEventRepository repository;

    public AnalyticsService(AccessEventRepository repository) {
        this.repository = repository;
    }

    // organizationId == null means "all organizations" (platform admin only)
    public SummaryResponse summary(Long organizationId, int hours) {
        Instant to = Instant.now().plusSeconds(60);
        Instant from = Instant.now().minus(hours, ChronoUnit.HOURS);

        List<AccessEventDocument> events = organizationId == null
                ? repository.findByOccurredAtBetween(from, to)
                : repository.findByOrganizationIdAndOccurredAtBetween(organizationId, from, to);

        long success = 0;
        long clientErrors = 0;
        long serverErrors = 0;
        long rateLimited = 0;
        long latencySum = 0;

        List<Long> latencies = new ArrayList<Long>();
        Map<String, Long> outcomeCounts = new HashMap<String, Long>();
        Map<String, RouteTotals> routeTotals = new LinkedHashMap<String, RouteTotals>();

        for(AccessEventDocument event : events) {
            boolean failed = event.getStatusCode() >= 400;

            if(event.getStatusCode() >= 500) {
                serverErrors++;
            }
            else if(event.getStatusCode() >= 400) {
                clientErrors++;
            }
            else {
                success++;
            }

            if(event.isRateLimited()) {
                rateLimited++;
            }

            latencySum += event.getLatencyMs();
            latencies.add(event.getLatencyMs());

            Long count = outcomeCounts.get(event.getOutcome());
            outcomeCounts.put(event.getOutcome(), count == null ? 1L : count + 1);

            String routeKey = event.getOrganizationId() + "/" + event.getRouteId();
            RouteTotals totals = routeTotals.get(routeKey);
            if(totals == null) {
                totals = new RouteTotals(event.getOrganizationId(), event.getRouteId());
                routeTotals.put(routeKey, totals);
            }
            totals.requests++;
            totals.latencySum += event.getLatencyMs();
            if(failed) {
                totals.errors++;
            }
            if(event.isRateLimited()) {
                totals.rateLimited++;
            }
        }

        long total = events.size();

        // Busiest outcome first
        List<Map.Entry<String, Long>> sortedOutcomes = new ArrayList<Map.Entry<String, Long>>(outcomeCounts.entrySet());
        Collections.sort(sortedOutcomes, new Comparator<Map.Entry<String, Long>>() {
            @Override
            public int compare(Map.Entry<String, Long> first, Map.Entry<String, Long> second) {
                return second.getValue().compareTo(first.getValue());
            }
        });
        Map<String, Long> outcomes = new LinkedHashMap<String, Long>();
        for(Map.Entry<String, Long> entry : sortedOutcomes) {
            outcomes.put(entry.getKey(), entry.getValue());
        }

        // Busiest route first
        List<RouteUsage> routes = new ArrayList<RouteUsage>();
        for(RouteTotals totals : routeTotals.values()) {
            routes.add(new RouteUsage(totals.organizationId, totals.routeId, totals.requests,
                    totals.errors, totals.rateLimited, round(totals.latencySum / (double) totals.requests)));
        }
        Collections.sort(routes, new Comparator<RouteUsage>() {
            @Override
            public int compare(RouteUsage first, RouteUsage second) {
                return Long.compare(second.getRequests(), first.getRequests());
            }
        });

        return new SummaryResponse(hours, total, success, clientErrors, serverErrors, rateLimited,
                total == 0 ? 0 : round((clientErrors + serverErrors) * 100.0 / total),
                total == 0 ? 0 : round(latencySum / (double) total),
                percentile95(latencies), outcomes, routes);
    }

    public List<AccessEventDocument> recent(Long organizationId, int limit) {
        PageRequest page = PageRequest.of(0, limit);

        return organizationId == null
                ? repository.findByOrderByOccurredAtDesc(page)
                : repository.findByOrganizationIdOrderByOccurredAtDesc(organizationId, page);
    }

    private long percentile95(List<Long> values) {
        if(values.isEmpty()) {
            return 0;
        }
        Collections.sort(values);
        int index = (int) Math.ceil(values.size() * 0.95) - 1;
        return values.get(Math.max(index, 0));
    }

    private double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static class RouteTotals {
        private final Long organizationId;
        private final String routeId;
        private long requests;
        private long errors;
        private long rateLimited;
        private long latencySum;

        private RouteTotals(Long organizationId, String routeId) {
            this.organizationId = organizationId;
            this.routeId = routeId;
        }
    }
}