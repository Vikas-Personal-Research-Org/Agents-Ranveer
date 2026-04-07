package com.ecom.order.dto;

public record OrderRequest(
        Long userId,
        String shippingAddress
) {
}
