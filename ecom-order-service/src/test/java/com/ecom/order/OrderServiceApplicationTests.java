package com.ecom.order;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@TestPropertySource(properties = {
        "eureka.client.enabled=false",
        "spring.cloud.openfeign.client.config.default.url=http://localhost:0"
})
class OrderServiceApplicationTests {

    @Test
    void contextLoads() {
    }
}
