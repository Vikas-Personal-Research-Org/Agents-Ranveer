package com.ecom.order.service;

import com.ecom.order.client.InventoryClient;
import com.ecom.order.client.NotificationClient;
import com.ecom.order.client.PaymentClient;
import com.ecom.order.client.dto.OrderEvent;
import com.ecom.order.client.dto.PaymentRequest;
import com.ecom.order.client.dto.PaymentResponse;
import com.ecom.order.client.dto.StockReservationRequest;
import com.ecom.order.client.dto.StockReservationResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ExternalServiceClientTest {

    @Mock
    private InventoryClient inventoryClient;

    @Mock
    private PaymentClient paymentClient;

    @Mock
    private NotificationClient notificationClient;

    @InjectMocks
    private ExternalServiceClient externalServiceClient;

    @Test
    void reserveInventory_ShouldReturnResponse() {
        StockReservationResponse expected = new StockReservationResponse(1L, true, 10, "Reserved");
        when(inventoryClient.reserveStock(any(StockReservationRequest.class))).thenReturn(expected);

        StockReservationResponse result = externalServiceClient.reserveInventory(1L, 5);

        assertNotNull(result);
        assertTrue(result.reserved());
        verify(inventoryClient).reserveStock(any(StockReservationRequest.class));
    }

    @Test
    void releaseInventory_ShouldCallClient() {
        StockReservationRequest request = new StockReservationRequest(1L, 5);

        externalServiceClient.releaseInventory(request);

        verify(inventoryClient).releaseStock(request);
    }

    @Test
    void releaseInventory_ShouldNotThrow_WhenClientFails() {
        StockReservationRequest request = new StockReservationRequest(1L, 5);
        doThrow(new RuntimeException("Service unavailable")).when(inventoryClient).releaseStock(request);

        assertDoesNotThrow(() -> externalServiceClient.releaseInventory(request));
    }

    @Test
    void processPayment_ShouldReturnResponse() {
        PaymentResponse expected = new PaymentResponse(1L, 1L, new BigDecimal("100"), "SUCCESS", "txn-1", "OK");
        when(paymentClient.processPayment(any(PaymentRequest.class))).thenReturn(expected);

        PaymentResponse result = externalServiceClient.processPayment(1L, 1L, new BigDecimal("100"));

        assertNotNull(result);
        assertEquals("SUCCESS", result.status());
        verify(paymentClient).processPayment(any(PaymentRequest.class));
    }

    @Test
    void sendOrderNotification_ShouldCallClient() {
        externalServiceClient.sendOrderNotification(1L, 1L, "CONFIRMED", new BigDecimal("100"));

        verify(notificationClient).sendOrderEvent(any(OrderEvent.class));
    }

    @Test
    void sendOrderNotification_ShouldNotThrow_WhenClientFails() {
        doThrow(new RuntimeException("Service unavailable")).when(notificationClient).sendOrderEvent(any());

        assertDoesNotThrow(() ->
                externalServiceClient.sendOrderNotification(1L, 1L, "CONFIRMED", new BigDecimal("100")));
    }

    @Test
    void reserveInventoryFallback_ShouldReturnUnreservedResponse() {
        StockReservationResponse result = externalServiceClient.reserveInventoryFallback(
                1L, 5, new RuntimeException("test"));

        assertNotNull(result);
        assertFalse(result.reserved());
        assertEquals("Inventory service unavailable", result.message());
    }

    @Test
    void processPaymentFallback_ShouldReturnFailedResponse() {
        PaymentResponse result = externalServiceClient.processPaymentFallback(
                1L, 1L, new BigDecimal("100"), new RuntimeException("test"));

        assertNotNull(result);
        assertEquals("FAILED", result.status());
        assertEquals("Payment service unavailable", result.message());
    }
}
