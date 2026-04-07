package com.ecom.order.client.dto;

public record StockReservationRequest(
        Long productId,
        Integer quantity
) {
}
