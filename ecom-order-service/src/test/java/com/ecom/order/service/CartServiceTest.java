package com.ecom.order.service;

import com.ecom.order.dto.CartItemRequest;
import com.ecom.order.dto.CartItemResponse;
import com.ecom.order.model.CartItem;
import com.ecom.order.repository.CartItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

    @Mock
    private CartItemRepository cartItemRepository;

    @InjectMocks
    private CartService cartService;

    private CartItem cartItem;
    private CartItemRequest cartItemRequest;

    @BeforeEach
    void setUp() {
        cartItem = new CartItem(1L, 101L, "Test Product", 2, new BigDecimal("29.99"));
        cartItem.setId(1L);

        cartItemRequest = new CartItemRequest(101L, "Test Product", 2, new BigDecimal("29.99"));
    }

    @Test
    void addToCart_ShouldCreateNewItem_WhenNotExists() {
        when(cartItemRepository.findByUserIdAndProductId(1L, 101L)).thenReturn(Optional.empty());
        when(cartItemRepository.save(any(CartItem.class))).thenReturn(cartItem);

        CartItemResponse response = cartService.addToCart(1L, cartItemRequest);

        assertNotNull(response);
        assertEquals(1L, response.userId());
        assertEquals(101L, response.productId());
        assertEquals("Test Product", response.productName());
        assertEquals(2, response.quantity());
        assertEquals(new BigDecimal("29.99"), response.price());
        verify(cartItemRepository).save(any(CartItem.class));
    }

    @Test
    void addToCart_ShouldUpdateQuantity_WhenItemExists() {
        CartItem existingItem = new CartItem(1L, 101L, "Test Product", 3, new BigDecimal("29.99"));
        existingItem.setId(1L);

        when(cartItemRepository.findByUserIdAndProductId(1L, 101L)).thenReturn(Optional.of(existingItem));
        when(cartItemRepository.save(any(CartItem.class))).thenAnswer(invocation -> {
            CartItem saved = invocation.getArgument(0);
            return saved;
        });

        CartItemResponse response = cartService.addToCart(1L, cartItemRequest);

        assertNotNull(response);
        assertEquals(5, response.quantity()); // 3 existing + 2 new
        verify(cartItemRepository).save(any(CartItem.class));
    }

    @Test
    void getCartByUserId_ShouldReturnCartItems() {
        CartItem item2 = new CartItem(1L, 102L, "Another Product", 1, new BigDecimal("49.99"));
        item2.setId(2L);

        when(cartItemRepository.findByUserId(1L)).thenReturn(List.of(cartItem, item2));

        List<CartItemResponse> responses = cartService.getCartByUserId(1L);

        assertEquals(2, responses.size());
        assertEquals("Test Product", responses.get(0).productName());
        assertEquals("Another Product", responses.get(1).productName());
    }

    @Test
    void getCartByUserId_ShouldReturnEmptyList_WhenNoItems() {
        when(cartItemRepository.findByUserId(99L)).thenReturn(List.of());

        List<CartItemResponse> responses = cartService.getCartByUserId(99L);

        assertTrue(responses.isEmpty());
    }

    @Test
    void updateCartItem_ShouldUpdateQuantity() {
        when(cartItemRepository.findById(1L)).thenReturn(Optional.of(cartItem));
        when(cartItemRepository.save(any(CartItem.class))).thenAnswer(invocation -> {
            CartItem saved = invocation.getArgument(0);
            return saved;
        });

        CartItemResponse response = cartService.updateCartItem(1L, 5);

        assertNotNull(response);
        assertEquals(5, response.quantity());
        verify(cartItemRepository).save(any(CartItem.class));
    }

    @Test
    void updateCartItem_ShouldThrowException_WhenNotFound() {
        when(cartItemRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(RuntimeException.class, () -> cartService.updateCartItem(99L, 5));
    }

    @Test
    void removeCartItem_ShouldDeleteItem() {
        when(cartItemRepository.existsById(1L)).thenReturn(true);
        doNothing().when(cartItemRepository).deleteById(1L);

        cartService.removeCartItem(1L);

        verify(cartItemRepository).deleteById(1L);
    }

    @Test
    void removeCartItem_ShouldThrowException_WhenNotFound() {
        when(cartItemRepository.existsById(99L)).thenReturn(false);

        assertThrows(RuntimeException.class, () -> cartService.removeCartItem(99L));
    }

    @Test
    void clearCart_ShouldDeleteAllUserItems() {
        doNothing().when(cartItemRepository).deleteByUserId(1L);

        cartService.clearCart(1L);

        verify(cartItemRepository).deleteByUserId(1L);
    }

    @Test
    void getCartItemsByUserId_ShouldReturnRawCartItems() {
        when(cartItemRepository.findByUserId(1L)).thenReturn(List.of(cartItem));

        List<CartItem> items = cartService.getCartItemsByUserId(1L);

        assertEquals(1, items.size());
        assertEquals(101L, items.get(0).getProductId());
    }
}
