package com.ecom.order.dto;

import java.math.BigDecimal;

public record CartItemResponse(
        Long id,
        Long userId,
        Long productId,
        String productName,
        Integer quantity,
        BigDecimal price
) {
}
