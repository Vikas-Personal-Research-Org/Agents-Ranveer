package com.ecom.order.exception;

public class InsufficientStockException extends RuntimeException {

    public InsufficientStockException(Long productId, String reason) {
        super("Insufficient stock for product " + productId + ": " + reason);
    }
}
