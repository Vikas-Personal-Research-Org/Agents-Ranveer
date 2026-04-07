package com.ecom.order.service;

import com.ecom.order.client.dto.PaymentResponse;
import com.ecom.order.client.dto.StockReservationRequest;
import com.ecom.order.client.dto.StockReservationResponse;
import com.ecom.order.dto.OrderResponse;
import com.ecom.order.exception.EmptyCartException;
import com.ecom.order.exception.InsufficientStockException;
import com.ecom.order.exception.OrderCancellationException;
import com.ecom.order.exception.OrderNotFoundException;
import com.ecom.order.model.CartItem;
import com.ecom.order.model.Order;
import com.ecom.order.model.OrderItem;
import com.ecom.order.model.OrderStatus;
import com.ecom.order.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private CartService cartService;

    @Mock
    private ExternalServiceClient externalServiceClient;

    @InjectMocks
    private OrderService orderService;

    private Order order;
    private CartItem cartItem;

    @BeforeEach
    void setUp() {
        order = new Order(1L, new BigDecimal("59.98"), OrderStatus.CREATED, "123 Main St");
        order.setId(1L);
        order.setCreatedAt(LocalDateTime.now());
        order.setUpdatedAt(LocalDateTime.now());

        OrderItem orderItem = new OrderItem(101L, "Test Product", 2, new BigDecimal("29.99"));
        orderItem.setId(1L);
        order.addItem(orderItem);

        cartItem = new CartItem(1L, 101L, "Test Product", 2, new BigDecimal("29.99"));
        cartItem.setId(1L);
    }

    @Test
    void checkout_ShouldCreateOrder_WhenInventoryAndPaymentSucceed() {
        when(cartService.getCartItemsByUserId(1L)).thenReturn(List.of(cartItem));
        when(externalServiceClient.reserveInventory(eq(101L), eq(2)))
                .thenReturn(new StockReservationResponse(101L, true, 10, "Reserved"));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0);
            saved.setId(1L);
            saved.setCreatedAt(LocalDateTime.now());
            return saved;
        });
        when(externalServiceClient.processPayment(anyLong(), eq(1L), any(BigDecimal.class)))
                .thenReturn(new PaymentResponse(1L, 1L, new BigDecimal("59.98"), "SUCCESS", "txn-123", "Payment successful"));
        doNothing().when(cartService).clearCart(1L);

        OrderResponse response = orderService.checkout(1L, "123 Main St");

        assertNotNull(response);
        assertEquals(1L, response.userId());
        assertEquals("CONFIRMED", response.status());
        verify(externalServiceClient).reserveInventory(101L, 2);
        verify(externalServiceClient).processPayment(anyLong(), eq(1L), any(BigDecimal.class));
        verify(cartService).clearCart(1L);
        verify(externalServiceClient).sendOrderNotification(anyLong(), eq(1L), eq("CONFIRMED"), any(BigDecimal.class));
    }

    @Test
    void checkout_ShouldThrowEmptyCartException_WhenCartIsEmpty() {
        when(cartService.getCartItemsByUserId(1L)).thenReturn(List.of());

        assertThrows(EmptyCartException.class, () -> orderService.checkout(1L, "123 Main St"));
    }

    @Test
    void checkout_ShouldCancelOrder_WhenPaymentFails() {
        when(cartService.getCartItemsByUserId(1L)).thenReturn(List.of(cartItem));
        when(externalServiceClient.reserveInventory(eq(101L), eq(2)))
                .thenReturn(new StockReservationResponse(101L, true, 10, "Reserved"));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order saved = invocation.getArgument(0);
            saved.setId(1L);
            saved.setCreatedAt(LocalDateTime.now());
            return saved;
        });
        when(externalServiceClient.processPayment(anyLong(), eq(1L), any(BigDecimal.class)))
                .thenReturn(new PaymentResponse(1L, 1L, new BigDecimal("59.98"), "FAILED", null, "Payment failed"));
        doNothing().when(cartService).clearCart(1L);

        OrderResponse response = orderService.checkout(1L, "123 Main St");

        assertNotNull(response);
        assertEquals("CANCELLED", response.status());
        verify(externalServiceClient).releaseInventory(any(StockReservationRequest.class));
    }

    @Test
    void checkout_ShouldThrowInsufficientStockException_WhenStockUnavailable() {
        when(cartService.getCartItemsByUserId(1L)).thenReturn(List.of(cartItem));
        when(externalServiceClient.reserveInventory(eq(101L), eq(2)))
                .thenReturn(new StockReservationResponse(101L, false, 0, "Insufficient stock"));

        assertThrows(InsufficientStockException.class, () -> orderService.checkout(1L, "123 Main St"));
    }

    @Test
    void getOrderById_ShouldReturnOrder() {
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        OrderResponse response = orderService.getOrderById(1L);

        assertNotNull(response);
        assertEquals(1L, response.id());
        assertEquals(1L, response.userId());
        assertEquals("CREATED", response.status());
        assertEquals(1, response.items().size());
    }

    @Test
    void getOrderById_ShouldThrowException_WhenNotFound() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () -> orderService.getOrderById(99L));
    }

    @Test
    void getOrdersByUserId_ShouldReturnOrders() {
        when(orderRepository.findByUserId(1L)).thenReturn(List.of(order));

        List<OrderResponse> responses = orderService.getOrdersByUserId(1L);

        assertEquals(1, responses.size());
        assertEquals(1L, responses.get(0).userId());
    }

    @Test
    void getOrdersByUserId_ShouldReturnEmptyList_WhenNoOrders() {
        when(orderRepository.findByUserId(99L)).thenReturn(List.of());

        List<OrderResponse> responses = orderService.getOrdersByUserId(99L);

        assertTrue(responses.isEmpty());
    }

    @Test
    void updateOrderStatus_ShouldUpdateStatus() {
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.updateOrderStatus(1L, "SHIPPED");

        assertEquals("SHIPPED", response.status());
        verify(orderRepository).save(any(Order.class));
        verify(externalServiceClient).sendOrderNotification(eq(1L), eq(1L), eq("SHIPPED"), any(BigDecimal.class));
    }

    @Test
    void updateOrderStatus_ShouldThrowException_WhenOrderNotFound() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class,
                () -> orderService.updateOrderStatus(99L, "SHIPPED"));
    }

    @Test
    void cancelOrder_ShouldCancelAndReleaseInventory() {
        order.setStatus(OrderStatus.CONFIRMED);
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.cancelOrder(1L);

        assertEquals("CANCELLED", response.status());
        verify(externalServiceClient).releaseInventory(any(StockReservationRequest.class));
        verify(externalServiceClient).sendOrderNotification(eq(1L), eq(1L), eq("CANCELLED"), any(BigDecimal.class));
    }

    @Test
    void cancelOrder_ShouldThrowException_WhenOrderDelivered() {
        order.setStatus(OrderStatus.DELIVERED);
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(OrderCancellationException.class, () -> orderService.cancelOrder(1L));
    }

    @Test
    void cancelOrder_ShouldThrowException_WhenOrderNotFound() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(OrderNotFoundException.class, () -> orderService.cancelOrder(99L));
    }
}
