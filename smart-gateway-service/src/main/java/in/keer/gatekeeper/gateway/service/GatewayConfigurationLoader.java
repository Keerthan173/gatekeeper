package in.keer.gatekeeper.gateway.service;

import in.keer.gatekeeper.gateway.client.ManagementApiClient;
import in.keer.gatekeeper.gateway.dto.GatewayRoute;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class GatewayConfigurationLoader implements ApplicationRunner {

    private final ManagementApiClient managementApiClient;
    private final RouteRegistry routeRegistry;

    public GatewayConfigurationLoader(ManagementApiClient managementApiClient, RouteRegistry routeRegistry) {
        this.managementApiClient = managementApiClient;
        this.routeRegistry = routeRegistry;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        refresh();
    }

    public void refresh() {
        List<GatewayRoute> routes = managementApiClient.fetchActiveRoutes();

//        for(GatewayRoute route : routes) {
//            System.out.println("Route : " + route.getTargetPathPrefix());
//        }

        // Store in atomic style PathPattern
        routeRegistry.replaceAll(routes);
    }
}