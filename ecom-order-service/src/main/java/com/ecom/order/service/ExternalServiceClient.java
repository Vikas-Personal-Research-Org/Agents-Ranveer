package com.ecom.order.service;

import com.ecom.order.client.InventoryClient;
import com.ecom.order.client.PaymentClient;
import com.ecom.order.client.dto.OrderEvent;
import com.ecom.order.client.dto.PaymentRequest;
import com.ecom.order.client.dto.PaymentResponse;
import com.ecom.order.client.dto.StockReservationRequest;
import com.ecom.order.client.dto.StockReservationResponse;
import com.ecom.order.event.OrderEventProducer;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
public class ExternalServiceClient {

    private static final Logger logger = LoggerFactory.getLogger(ExternalServiceClient.class);

    private final InventoryClient inventoryClient;
    private final PaymentClient paymentClient;
    private final OrderEventProducer orderEventProducer;

    public ExternalServiceClient(InventoryClient inventoryClient,
                                 PaymentClient paymentClient,
                                 OrderEventProducer orderEventProducer) {
        this.inventoryClient = inventoryClient;
        this.paymentClient = paymentClient;
        this.orderEventProducer = orderEventProducer;
    }

    @Retry(name = "inventoryService")
    @CircuitBreaker(name = "inventoryService", fallbackMethod = "reserveInventoryFallback")
    public StockReservationResponse reserveInventory(Long productId, Integer quantity) {
        return inventoryClient.reserveStock(new StockReservationRequest(productId, quantity));
    }

    public StockReservationResponse reserveInventoryFallback(Long productId, Integer quantity, Throwable t) {
        logger.error("Circuit breaker: Inventory service unavailable for product {}: {}", productId, t.getMessage());
        return new StockReservationResponse(productId, false, 0, "Inventory service unavailable");
    }

    public void releaseInventory(StockReservationRequest request) {
        try {
            inventoryClient.releaseStock(request);
        } catch (Exception e) {
            logger.error("Failed to release inventory for product {}: {}", request.productId(), e.getMessage());
        }
    }

    @CircuitBreaker(name = "paymentService", fallbackMethod = "processPaymentFallback")
    public PaymentResponse processPayment(Long orderId, Long userId, BigDecimal amount) {
        return paymentClient.processPayment(new PaymentRequest(orderId, userId, amount, "MOCK_CARD"));
    }

    public PaymentResponse processPaymentFallback(Long orderId, Long userId, BigDecimal amount, Throwable t) {
        logger.error("Circuit breaker: Payment service unavailable for order {}: {}", orderId, t.getMessage());
        return new PaymentResponse(null, orderId, amount, "FAILED", null, "Payment service unavailable");
    }

    public void sendOrderNotification(Long orderId, Long userId, String orderStatus, BigDecimal totalAmount) {
        OrderEvent event = new OrderEvent(orderId, userId, orderStatus, totalAmount);
        orderEventProducer.publishNotificationEvent(event);
        logger.info("Order notification event published to Kafka for order {} with status {}", orderId, orderStatus);
    }

    public void publishOrderEvent(Long orderId, Long userId, String orderStatus, BigDecimal totalAmount) {
        OrderEvent event = new OrderEvent(orderId, userId, orderStatus, totalAmount);
        orderEventProducer.publishOrderEvent(event);
    }
}
