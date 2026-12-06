package in.keer.gatekeeper.gateway.model;

import in.keer.gatekeeper.gateway.dto.GatewayRoute;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.web.util.pattern.PathPattern;

@Getter
@AllArgsConstructor
public class CompiledRoute {

    private GatewayRoute gatewayRoute;
    private PathPattern pathPattern;        // Store pathPattern in special type PathPattern
    private String sourcePathPrefix;
}