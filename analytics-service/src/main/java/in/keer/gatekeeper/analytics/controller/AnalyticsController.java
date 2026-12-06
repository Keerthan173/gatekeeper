package in.keer.gatekeeper.analytics.controller;

import in.keer.gatekeeper.analytics.dto.SummaryResponse;
import in.keer.gatekeeper.analytics.model.AccessEventDocument;
import in.keer.gatekeeper.analytics.service.AnalyticsService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    public AnalyticsController(AnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/summary")
    public ResponseEntity<SummaryResponse> summary(
            @RequestParam(defaultValue = "24") int hours,
            @RequestParam(required = false) Long organizationId,
            JwtAuthenticationToken authentication) {

        int safeHours = Math.min(Math.max(hours, 1), 720);

        return ResponseEntity.ok(analyticsService.summary(
                resolveOrganization(authentication, organizationId), safeHours));
    }

    @GetMapping("/recent")
    public ResponseEntity<List<AccessEventDocument>> recent(
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) Long organizationId,
            JwtAuthenticationToken authentication) {

        int safeLimit = Math.min(Math.max(limit, 1), 100);

        return ResponseEntity.ok(analyticsService.recent(
                resolveOrganization(authentication, organizationId), safeLimit));
    }

    // A tenant admin can only ever see its own organization, whatever it asks for.
    // A platform admin sees everything, or one organization if it asks for it.
    private Long resolveOrganization(JwtAuthenticationToken authentication, Long requestedOrganizationId) {
        String role = authentication.getToken().getClaimAsString("role");

        if("TENANT_ADMIN".equals(role)) {
            Object claim = authentication.getToken().getClaim("organizationId");

            if(!(claim instanceof Number)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Token has no organization");
            }
            return ((Number) claim).longValue();
        }
        return requestedOrganizationId;
    }
}