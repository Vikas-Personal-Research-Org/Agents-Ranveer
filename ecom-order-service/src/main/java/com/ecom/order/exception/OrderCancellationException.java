package com.ecom.order.exception;

public class OrderCancellationException extends RuntimeException {

    public OrderCancellationException(Long orderId) {
        super("Cannot cancel a delivered order with id: " + orderId);
    }
}
