package com.ecom.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record OrderTrackingResponse(
        Long orderId,
        String currentStatus,
        BigDecimal totalAmount,
        String shippingAddress,
        List<TrackingStep> timeline,
        String estimatedDelivery
) {
    public record TrackingStep(
            String status,
            String description,
            LocalDateTime timestamp,
            boolean completed
    ) {}
}
