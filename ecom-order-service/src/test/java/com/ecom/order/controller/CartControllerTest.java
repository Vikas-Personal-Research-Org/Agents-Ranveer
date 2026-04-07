package com.ecom.order.controller;

import com.ecom.order.dto.CartItemRequest;
import com.ecom.order.dto.CartItemResponse;
import com.ecom.order.service.CartService;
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
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(CartController.class)
@AutoConfigureMockMvc(addFilters = false)
class CartControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CartService cartService;

    @Autowired
    private ObjectMapper objectMapper;

    private CartItemResponse cartItemResponse;
    private CartItemRequest cartItemRequest;

    @BeforeEach
    void setUp() {
        cartItemResponse = new CartItemResponse(1L, 1L, 101L, "Test Product", 2, new BigDecimal("29.99"));
        cartItemRequest = new CartItemRequest(101L, "Test Product", 2, new BigDecimal("29.99"));
    }

    @Test
    void addToCart_ShouldReturn201() throws Exception {
        when(cartService.addToCart(eq(1L), any(CartItemRequest.class))).thenReturn(cartItemResponse);

        mockMvc.perform(post("/api/cart")
                        .param("userId", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cartItemRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.productName").value("Test Product"))
                .andExpect(jsonPath("$.quantity").value(2));
    }

    @Test
    void getCart_ShouldReturnCartItems() throws Exception {
        when(cartService.getCartByUserId(1L)).thenReturn(List.of(cartItemResponse));

        mockMvc.perform(get("/api/cart/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].productName").value("Test Product"));
    }

    @Test
    void getCart_ShouldReturnEmptyList() throws Exception {
        when(cartService.getCartByUserId(99L)).thenReturn(List.of());

        mockMvc.perform(get("/api/cart/99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void updateCartItem_ShouldReturnUpdatedItem() throws Exception {
        CartItemResponse updated = new CartItemResponse(1L, 1L, 101L, "Test Product", 5, new BigDecimal("29.99"));
        when(cartService.updateCartItem(1L, 5)).thenReturn(updated);

        mockMvc.perform(put("/api/cart/1")
                        .param("quantity", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quantity").value(5));
    }

    @Test
    void removeCartItem_ShouldReturn204() throws Exception {
        doNothing().when(cartService).removeCartItem(1L);

        mockMvc.perform(delete("/api/cart/1"))
                .andExpect(status().isNoContent());
    }

    @Test
    void clearCart_ShouldReturn204() throws Exception {
        doNothing().when(cartService).clearCart(1L);

        mockMvc.perform(delete("/api/cart/user/1"))
                .andExpect(status().isNoContent());
    }
}
