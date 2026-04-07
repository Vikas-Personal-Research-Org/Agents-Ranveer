package com.ecom.order.client;

import com.ecom.order.client.dto.OrderEvent;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "notification-service")
public interface NotificationClient {

    @PostMapping("/api/notifications/order-event")
    void sendOrderEvent(@RequestBody OrderEvent event);
}
