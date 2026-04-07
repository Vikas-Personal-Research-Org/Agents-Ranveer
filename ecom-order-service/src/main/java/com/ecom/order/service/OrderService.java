package com.ecom.order.service;

import com.ecom.order.client.dto.PaymentResponse;
import com.ecom.order.client.dto.StockReservationRequest;
import com.ecom.order.client.dto.StockReservationResponse;
import com.ecom.order.dto.OrderItemResponse;
import com.ecom.order.dto.OrderResponse;
import com.ecom.order.dto.OrderTrackingResponse;
import com.ecom.order.exception.EmptyCartException;
import com.ecom.order.exception.InsufficientStockException;
import com.ecom.order.exception.OrderCancellationException;
import com.ecom.order.exception.OrderNotFoundException;
import com.ecom.order.model.CartItem;
import com.ecom.order.model.Order;
import com.ecom.order.model.OrderItem;
import com.ecom.order.model.OrderStatus;
import com.ecom.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private static final Logger logger = LoggerFactory.getLogger(OrderService.class);

    private static final String PAYMENT_SUCCESS = "SUCCESS";

    private final OrderRepository orderRepository;
    private final CartService cartService;
    private final ExternalServiceClient externalServiceClient;

    public OrderService(OrderRepository orderRepository,
                        CartService cartService,
                        ExternalServiceClient externalServiceClient) {
        this.orderRepository = orderRepository;
        this.cartService = cartService;
        this.externalServiceClient = externalServiceClient;
    }

    @Transactional
    public OrderResponse checkout(Long userId, String shippingAddress) {
        // 1. Get cart items
        List<CartItem> cartItems = cartService.getCartItemsByUserId(userId);
        if (cartItems.isEmpty()) {
            throw new EmptyCartException(userId);
        }

        // 2. Reserve inventory for each item
        List<StockReservationRequest> reservedItems = new ArrayList<>();
        for (CartItem item : cartItems) {
            StockReservationResponse reservation = externalServiceClient.reserveInventory(
                    item.getProductId(), item.getQuantity());

            if (reservation == null || !reservation.reserved()) {
                // Rollback already reserved items
                rollbackReservations(reservedItems);
                String msg = reservation != null ? reservation.message() : "Inventory service unavailable";
                throw new InsufficientStockException(item.getProductId(), msg);
            }
            reservedItems.add(new StockReservationRequest(item.getProductId(), item.getQuantity()));
        }

        // 3. Calculate total
        BigDecimal totalAmount = cartItems.stream()
                .map(item -> item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // 4. Create order
        Order order = new Order(userId, totalAmount, OrderStatus.CREATED,
                shippingAddress != null ? shippingAddress : "Default Address");
        for (CartItem cartItem : cartItems) {
            OrderItem orderItem = new OrderItem(
                    cartItem.getProductId(),
                    cartItem.getProductName(),
                    cartItem.getQuantity(),
                    cartItem.getPrice()
            );
            order.addItem(orderItem);
        }
        order = orderRepository.save(order);

        // 5. Process payment
        PaymentResponse paymentResponse = externalServiceClient.processPayment(
                order.getId(), userId, totalAmount);

        if (paymentResponse != null && PAYMENT_SUCCESS.equals(paymentResponse.status())) {
            order.setStatus(OrderStatus.CONFIRMED);
            logger.info("Payment successful for order {}", order.getId());
        } else {
            order.setStatus(OrderStatus.CANCELLED);
            rollbackReservations(reservedItems);
            logger.warn("Payment failed for order {}", order.getId());
        }
        order = orderRepository.save(order);

        // 6. Clear cart
        cartService.clearCart(userId);

        // 7. Publish events to Kafka (async)
        externalServiceClient.publishOrderEvent(
                order.getId(), userId, order.getStatus().name(), totalAmount);
        externalServiceClient.sendOrderNotification(
                order.getId(), userId, order.getStatus().name(), totalAmount);

        return toResponse(order);
    }

    public OrderResponse getOrderById(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        return toResponse(order);
    }

    public List<OrderResponse> getOrdersByUserId(Long userId) {
        return orderRepository.findByUserId(userId)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public OrderTrackingResponse trackOrder(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));

        List<OrderTrackingResponse.TrackingStep> timeline = buildTimeline(order);
        String estimatedDelivery = estimateDelivery(order);

        return new OrderTrackingResponse(
                order.getId(),
                order.getStatus().name(),
                order.getTotalAmount(),
                order.getShippingAddress(),
                timeline,
                estimatedDelivery
        );
    }

    public OrderResponse updateOrderStatus(Long id, String status) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        OrderStatus newStatus = OrderStatus.valueOf(status);
        order.setStatus(newStatus);
        order = orderRepository.save(order);

        externalServiceClient.publishOrderEvent(
                order.getId(), order.getUserId(), newStatus.name(), order.getTotalAmount());
        externalServiceClient.sendOrderNotification(
                order.getId(), order.getUserId(), newStatus.name(), order.getTotalAmount());

        return toResponse(order);
    }

    public OrderResponse cancelOrder(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException(id));
        if (order.getStatus() == OrderStatus.DELIVERED) {
            throw new OrderCancellationException(id);
        }
        order.setStatus(OrderStatus.CANCELLED);
        order = orderRepository.save(order);

        // Release inventory for cancelled order items
        for (OrderItem item : order.getItems()) {
            externalServiceClient.releaseInventory(
                    new StockReservationRequest(item.getProductId(), item.getQuantity()));
        }

        // Send cancellation notification
        externalServiceClient.sendOrderNotification(
                order.getId(), order.getUserId(), OrderStatus.CANCELLED.name(), order.getTotalAmount());

        return toResponse(order);
    }

    private List<OrderTrackingResponse.TrackingStep> buildTimeline(Order order) {
        OrderStatus current = order.getStatus();
        OrderStatus[] flow = {
            OrderStatus.CREATED, OrderStatus.CONFIRMED, OrderStatus.PROCESSING,
            OrderStatus.SHIPPED, OrderStatus.DELIVERED
        };

        List<OrderTrackingResponse.TrackingStep> steps = new ArrayList<>();
        for (OrderStatus step : flow) {
            boolean completed = step.ordinal() <= current.ordinal()
                    && current != OrderStatus.CANCELLED;
            steps.add(new OrderTrackingResponse.TrackingStep(
                    step.name(),
                    describeStatus(step),
                    completed ? order.getCreatedAt() : null,
                    completed
            ));
        }

        if (current == OrderStatus.CANCELLED) {
            steps.add(new OrderTrackingResponse.TrackingStep(
                    "CANCELLED", "Order has been cancelled",
                    order.getUpdatedAt(), true));
        }
        return steps;
    }

    private String describeStatus(OrderStatus status) {
        return switch (status) {
            case CREATED -> "Order placed";
            case CONFIRMED -> "Order confirmed and payment received";
            case PROCESSING -> "Order is being prepared for shipment";
            case PAYMENT_PENDING -> "Awaiting payment";
            case PAID -> "Payment received";
            case SHIPPED -> "Order shipped";
            case DELIVERED -> "Order delivered";
            case CANCELLED -> "Order cancelled";
        };
    }

    private String estimateDelivery(Order order) {
        if (order.getStatus() == OrderStatus.CANCELLED) return "N/A";
        if (order.getStatus() == OrderStatus.DELIVERED) return "Delivered";
        LocalDateTime estimated = order.getCreatedAt().plusDays(5);
        return estimated.toLocalDate().toString();
    }

    private void rollbackReservations(List<StockReservationRequest> reservedItems) {
        for (StockReservationRequest reserved : reservedItems) {
            externalServiceClient.releaseInventory(reserved);
        }
    }

    private OrderResponse toResponse(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(item -> new OrderItemResponse(
                        item.getId(),
                        item.getProductId(),
                        item.getProductName(),
                        item.getQuantity(),
                        item.getPrice()
                ))
                .collect(Collectors.toList());

        return new OrderResponse(
                order.getId(),
                order.getUserId(),
                order.getTotalAmount(),
                order.getStatus().name(),
                order.getShippingAddress(),
                itemResponses,
                order.getCreatedAt()
        );
    }
}
