package com.ecom.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record OrderResponse(
        Long id,
        Long userId,
        BigDecimal totalAmount,
        String status,
        String shippingAddress,
        List<OrderItemResponse> items,
        LocalDateTime createdAt
) {
}
