package com.ecom.order.client.dto;

public record StockReservationResponse(
        Long productId,
        Boolean reserved,
        Integer availableQuantity,
        String message
) {
}
