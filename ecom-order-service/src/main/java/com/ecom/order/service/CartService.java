package com.ecom.order.service;

import com.ecom.order.dto.CartItemRequest;
import com.ecom.order.dto.CartItemResponse;
import com.ecom.order.model.CartItem;
import com.ecom.order.repository.CartItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class CartService {

    private final CartItemRepository cartItemRepository;

    public CartService(CartItemRepository cartItemRepository) {
        this.cartItemRepository = cartItemRepository;
    }

    public CartItemResponse addToCart(Long userId, CartItemRequest request) {
        // Check if item already in cart for this user
        var existing = cartItemRepository.findByUserIdAndProductId(userId, request.productId());
        if (existing.isPresent()) {
            CartItem cartItem = existing.get();
            cartItem.setQuantity(cartItem.getQuantity() + request.quantity());
            cartItem = cartItemRepository.save(cartItem);
            return toResponse(cartItem);
        }

        CartItem cartItem = new CartItem(
                userId,
                request.productId(),
                request.productName(),
                request.quantity(),
                request.price()
        );
        cartItem = cartItemRepository.save(cartItem);
        return toResponse(cartItem);
    }

    public List<CartItemResponse> getCartByUserId(Long userId) {
        return cartItemRepository.findByUserId(userId)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public CartItemResponse updateCartItem(Long cartItemId, Integer quantity) {
        CartItem cartItem = cartItemRepository.findById(cartItemId)
                .orElseThrow(() -> new RuntimeException("Cart item not found with id: " + cartItemId));
        cartItem.setQuantity(quantity);
        cartItem = cartItemRepository.save(cartItem);
        return toResponse(cartItem);
    }

    public void removeCartItem(Long cartItemId) {
        if (!cartItemRepository.existsById(cartItemId)) {
            throw new RuntimeException("Cart item not found with id: " + cartItemId);
        }
        cartItemRepository.deleteById(cartItemId);
    }

    @Transactional
    public void clearCart(Long userId) {
        cartItemRepository.deleteByUserId(userId);
    }

    public List<CartItem> getCartItemsByUserId(Long userId) {
        return cartItemRepository.findByUserId(userId);
    }

    private CartItemResponse toResponse(CartItem cartItem) {
        return new CartItemResponse(
                cartItem.getId(),
                cartItem.getUserId(),
                cartItem.getProductId(),
                cartItem.getProductName(),
                cartItem.getQuantity(),
                cartItem.getPrice()
        );
    }
}
