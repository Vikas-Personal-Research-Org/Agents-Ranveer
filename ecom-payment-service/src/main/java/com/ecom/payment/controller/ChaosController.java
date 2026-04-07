package com.ecom.payment.controller;

import com.ecom.payment.service.PaymentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/chaos")
public class ChaosController {

    private final PaymentService paymentService;

    public ChaosController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/enable")
    public ResponseEntity<Map<String, Object>> enableChaos() {
        paymentService.setChaosEnabled(true);
        return ResponseEntity.ok(Map.of("chaos", true, "message",
                "Chaos mode enabled. processPayment will throw PaymentProcessingException (HTTP 500)."));
    }

    @PostMapping("/disable")
    public ResponseEntity<Map<String, Object>> disableChaos() {
        paymentService.setChaosEnabled(false);
        return ResponseEntity.ok(Map.of("chaos", false, "message", "Chaos mode disabled. Normal operation resumed."));
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> chaosStatus() {
        return ResponseEntity.ok(Map.of("chaos", paymentService.isChaosEnabled()));
    }
}
