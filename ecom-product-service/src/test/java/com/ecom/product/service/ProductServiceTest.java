package com.ecom.product.service;

import com.ecom.product.dto.ProductRequest;
import com.ecom.product.dto.ProductResponse;
import com.ecom.product.exception.ProductNotFoundException;
import com.ecom.product.model.Category;
import com.ecom.product.model.Product;
import com.ecom.product.repository.CategoryRepository;
import com.ecom.product.repository.ProductRepository;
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
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CategoryRepository categoryRepository;

    @InjectMocks
    private ProductService productService;

    private Category category;
    private Product product;

    @BeforeEach
    void setUp() {
        category = new Category(1L, "Electronics", "Electronic devices");

        product = new Product();
        product.setId(1L);
        product.setName("Wireless Headphones");
        product.setDescription("Premium headphones");
        product.setPrice(new BigDecimal("79.99"));
        product.setImageUrl("https://example.com/headphones.jpg");
        product.setCategory(category);
        product.setActive(true);
        product.setCreatedAt(LocalDateTime.now());
        product.setUpdatedAt(LocalDateTime.now());
    }

    @Test
    void createProduct_ShouldReturnProductResponse() {
        ProductRequest request = new ProductRequest("Wireless Headphones", "Premium headphones",
                new BigDecimal("79.99"), "https://example.com/headphones.jpg", 1L, true);

        when(categoryRepository.findById(1L)).thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class))).thenReturn(product);

        ProductResponse response = productService.createProduct(request);

        assertNotNull(response);
        assertEquals("Wireless Headphones", response.name());
        assertEquals(new BigDecimal("79.99"), response.price());
        assertEquals("Electronics", response.categoryName());
        verify(productRepository, times(1)).save(any(Product.class));
    }

    @Test
    void getProductById_ShouldReturnProduct() {
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));

        ProductResponse response = productService.getProductById(1L);

        assertNotNull(response);
        assertEquals(1L, response.id());
        assertEquals("Wireless Headphones", response.name());
    }

    @Test
    void getProductById_ShouldThrowException_WhenNotFound() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ProductNotFoundException.class, () -> productService.getProductById(99L));
    }

    @Test
    void getAllProducts_ShouldReturnList() {
        when(productRepository.findAll()).thenReturn(List.of(product));

        List<ProductResponse> responses = productService.getAllProducts();

        assertEquals(1, responses.size());
        assertEquals("Wireless Headphones", responses.get(0).name());
    }

    @Test
    void updateProduct_ShouldReturnUpdatedProduct() {
        ProductRequest request = new ProductRequest("Updated Headphones", "Updated description",
                new BigDecimal("89.99"), "https://example.com/updated.jpg", 1L, true);

        Product updatedProduct = new Product();
        updatedProduct.setId(1L);
        updatedProduct.setName("Updated Headphones");
        updatedProduct.setDescription("Updated description");
        updatedProduct.setPrice(new BigDecimal("89.99"));
        updatedProduct.setImageUrl("https://example.com/updated.jpg");
        updatedProduct.setCategory(category);
        updatedProduct.setActive(true);
        updatedProduct.setCreatedAt(LocalDateTime.now());

        when(productRepository.findById(1L)).thenReturn(Optional.of(product));
        when(categoryRepository.findById(1L)).thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class))).thenReturn(updatedProduct);

        ProductResponse response = productService.updateProduct(1L, request);

        assertEquals("Updated Headphones", response.name());
        assertEquals(new BigDecimal("89.99"), response.price());
    }

    @Test
    void deleteProduct_ShouldDeleteProduct() {
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));
        doNothing().when(productRepository).delete(product);

        productService.deleteProduct(1L);

        verify(productRepository, times(1)).delete(product);
    }

    @Test
    void deleteProduct_ShouldThrowException_WhenNotFound() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ProductNotFoundException.class, () -> productService.deleteProduct(99L));
    }

    @Test
    void getProductsByCategory_ShouldReturnList() {
        when(productRepository.findByCategory_Id(1L)).thenReturn(List.of(product));

        List<ProductResponse> responses = productService.getProductsByCategory(1L);

        assertEquals(1, responses.size());
        assertEquals("Electronics", responses.get(0).categoryName());
    }

    @Test
    void searchProducts_ShouldReturnMatchingProducts() {
        when(productRepository.findByNameContainingIgnoreCase("headphones")).thenReturn(List.of(product));

        List<ProductResponse> responses = productService.searchProducts("headphones");

        assertEquals(1, responses.size());
        assertEquals("Wireless Headphones", responses.get(0).name());
    }

    @Test
    void filterByPriceRange_ShouldReturnFilteredProducts() {
        when(productRepository.findByPriceBetween(new BigDecimal("50"), new BigDecimal("100")))
                .thenReturn(List.of(product));

        List<ProductResponse> responses = productService.filterByPriceRange(
                new BigDecimal("50"), new BigDecimal("100"), null);

        assertEquals(1, responses.size());
    }

    @Test
    void filterByPriceRange_WithCategory_ShouldReturnFilteredProducts() {
        when(productRepository.findByCategory_IdAndPriceBetween(1L, new BigDecimal("50"), new BigDecimal("100")))
                .thenReturn(List.of(product));

        List<ProductResponse> responses = productService.filterByPriceRange(
                new BigDecimal("50"), new BigDecimal("100"), 1L);

        assertEquals(1, responses.size());
    }
}
