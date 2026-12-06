package in.keer.gatekeeper.gateway.controller;

import in.keer.gatekeeper.gateway.service.GatewayService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GatewayController {

    private final GatewayService gatewayService;

    public GatewayController(GatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    @RequestMapping("/**")
    public ResponseEntity<byte[]> proxy(HttpServletRequest request) {
        return gatewayService.handle(request);
    }
    // /** is used to capture requests coming to any URL.
    // HttpServletRequest is used because we don't know what request the client will send.
    // ResponseEntity<byte[]> is used because we don't know what type of response the backend will return.
}