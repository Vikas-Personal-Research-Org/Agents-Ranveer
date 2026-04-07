# ecom-order-service

Order management microservice for the e-commerce platform. Handles shopping cart, checkout, order lifecycle, and integrates with Inventory, Payment, and Notification services.

## Tech Stack

- Java 21, Spring Boot 3.4.1, Spring Cloud 2024.0.0
- Spring Data JPA with H2 (in-memory)
- Spring Cloud OpenFeign for inter-service communication
- Resilience4j for circuit breaker protection
- SpringDoc OpenAPI for API documentation

## Port

**8083**

## API Endpoints

### Cart

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/api/cart` | Add item to cart |
| GET | `/api/cart/{userId}` | Get cart items for user |
| PUT | `/api/cart/{cartItemId}` | Update cart item quantity |
| DELETE | `/api/cart/{cartItemId}` | Remove item from cart |
| DELETE | `/api/cart/user/{userId}` | Clear user's cart |

### Orders

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/api/orders/checkout/{userId}` | Checkout (create order from cart) |
| GET | `/api/orders/{id}` | Get order by ID |
| GET | `/api/orders/user/{userId}` | Get orders for user |
| PUT | `/api/orders/{id}/status?status=X` | Update order status |
| PUT | `/api/orders/{id}/cancel` | Cancel order |

## Inter-Service Communication

- **Inventory Service**: Reserve/release stock during checkout via Feign
- **Payment Service**: Process payment during checkout via Feign
- **Notification Service**: Send order event notifications via Feign

## Circuit Breaker

Resilience4j circuit breakers protect calls to Inventory and Payment services:
- Sliding window size: 10
- Failure rate threshold: 50%
- Wait duration in open state: 5 seconds

## Build and Run

```bash
mvn clean package
java -jar target/ecom-order-service-0.0.1-SNAPSHOT.jar
```

## Access Points

- Swagger UI: http://localhost:8083/swagger-ui.html
- H2 Console: http://localhost:8083/h2-console
- Actuator Health: http://localhost:8083/actuator/health
