package com.ecom.order.client;

import com.ecom.order.client.dto.InventoryResponse;
import com.ecom.order.client.dto.StockReservationRequest;
import com.ecom.order.client.dto.StockReservationResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "inventory-service")
public interface InventoryClient {

    @GetMapping("/api/inventory/{productId}")
    InventoryResponse getInventory(@PathVariable Long productId);

    @PostMapping("/api/inventory/reserve")
    StockReservationResponse reserveStock(@RequestBody StockReservationRequest request);

    @PostMapping("/api/inventory/release")
    StockReservationResponse releaseStock(@RequestBody StockReservationRequest request);
}
