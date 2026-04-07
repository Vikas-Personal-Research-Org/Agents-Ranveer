package com.ecom.order.controller;

import com.ecom.order.dto.OrderItemResponse;
import com.ecom.order.dto.OrderRequest;
import com.ecom.order.dto.OrderResponse;
import com.ecom.order.exception.OrderNotFoundException;
import com.ecom.order.service.OrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(OrderController.class)
@AutoConfigureMockMvc(addFilters = false)
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService orderService;

    @Autowired
    private ObjectMapper objectMapper;

    private OrderResponse orderResponse;

    @BeforeEach
    void setUp() {
        OrderItemResponse itemResponse = new OrderItemResponse(1L, 101L, "Test Product", 2, new BigDecimal("29.99"));
        orderResponse = new OrderResponse(1L, 1L, new BigDecimal("59.98"), "CONFIRMED",
                "123 Main St", List.of(itemResponse), LocalDateTime.now());
    }

    @Test
    void checkout_ShouldReturn201() throws Exception {
        when(orderService.checkout(eq(1L), any())).thenReturn(orderResponse);

        OrderRequest request = new OrderRequest(1L, "123 Main St");
        mockMvc.perform(post("/api/orders/checkout/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void checkout_WithoutBody_ShouldReturn201() throws Exception {
        when(orderService.checkout(eq(1L), any())).thenReturn(orderResponse);

        mockMvc.perform(post("/api/orders/checkout/1")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isCreated());
    }

    @Test
    void getOrderById_ShouldReturnOrder() throws Exception {
        when(orderService.getOrderById(1L)).thenReturn(orderResponse);

        mockMvc.perform(get("/api/orders/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.userId").value(1))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void getOrderById_ShouldReturn404_WhenNotFound() throws Exception {
        when(orderService.getOrderById(99L)).thenThrow(new OrderNotFoundException(99L));

        mockMvc.perform(get("/api/orders/99"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getOrdersByUserId_ShouldReturnOrders() throws Exception {
        when(orderService.getOrdersByUserId(1L)).thenReturn(List.of(orderResponse));

        mockMvc.perform(get("/api/orders/user/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(1));
    }

    @Test
    void getOrdersByUserId_ShouldReturnEmptyList() throws Exception {
        when(orderService.getOrdersByUserId(99L)).thenReturn(List.of());

        mockMvc.perform(get("/api/orders/user/99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void updateOrderStatus_ShouldReturnUpdatedOrder() throws Exception {
        OrderResponse shipped = new OrderResponse(1L, 1L, new BigDecimal("59.98"), "SHIPPED",
                "123 Main St", orderResponse.items(), LocalDateTime.now());
        when(orderService.updateOrderStatus(1L, "SHIPPED")).thenReturn(shipped);

        mockMvc.perform(put("/api/orders/1/status")
                        .param("status", "SHIPPED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));
    }

    @Test
    void cancelOrder_ShouldReturnCancelledOrder() throws Exception {
        OrderResponse cancelled = new OrderResponse(1L, 1L, new BigDecimal("59.98"), "CANCELLED",
                "123 Main St", orderResponse.items(), LocalDateTime.now());
        when(orderService.cancelOrder(1L)).thenReturn(cancelled);

        mockMvc.perform(put("/api/orders/1/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void cancelOrder_ShouldReturn404_WhenNotFound() throws Exception {
        when(orderService.cancelOrder(99L)).thenThrow(new OrderNotFoundException(99L));

        mockMvc.perform(put("/api/orders/99/cancel"))
                .andExpect(status().isNotFound());
    }
}
