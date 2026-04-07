package com.ecom.observability.controller;

import com.ecom.observability.service.AlertWebhookService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/webhook")
public class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);

    private final AlertWebhookService alertWebhookService;

    public AlertWebhookController(AlertWebhookService alertWebhookService) {
        this.alertWebhookService = alertWebhookService;
    }

    /**
     * Grafana alert webhook. Configure contact point URL: http://observability-agent:8090/webhook/alert
     */
    @PostMapping(value = "/alert", consumes = "*/*")
    public ResponseEntity<Void> handleAlert(@RequestBody(required = false) String body) {
        log.info("Alert webhook received: {}", body != null && !body.isEmpty() ? body : "(empty body)");
        if (body != null && !body.isEmpty()) {
            alertWebhookService.analyzeAlertAsync(body);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/alert")
    public ResponseEntity<String> alertInfo() {
        return ResponseEntity.ok("Observability agent alert webhook. Use POST with application/json for Grafana alerts.");
    }
}
