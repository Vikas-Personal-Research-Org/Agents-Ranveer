package com.ecom.order.dto;

import java.math.BigDecimal;

public record CartItemRequest(
        Long productId,
        String productName,
        Integer quantity,
        BigDecimal price
) {
}
