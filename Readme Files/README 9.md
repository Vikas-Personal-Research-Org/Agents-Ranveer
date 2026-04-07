# ecom-api-gateway

API Gateway for the E-Commerce microservices platform, built with Spring Cloud Gateway.

## Overview

This gateway acts as the single entry point for all client requests, routing them to the appropriate downstream microservices via Eureka service discovery.

## Routes

| Route               | Path                              | Service              |
|---------------------|-----------------------------------|----------------------|
| user-service        | /api/users/**                     | user-service         |
| product-service     | /api/products/**, /api/categories/** | product-service   |
| inventory-service   | /api/inventory/**                 | inventory-service    |
| order-service       | /api/orders/**, /api/cart/**      | order-service        |
| payment-service     | /api/payments/**                  | payment-service      |
| notification-service| /api/notifications/**             | notification-service |

## Tech Stack

- Java 21
- Spring Boot 3.4.1
- Spring Cloud Gateway 2024.0.0
- Netflix Eureka Client
- Spring Boot Actuator

## Prerequisites

- Java 21+
- Maven 3.9+
- Eureka Server running on http://localhost:8761

## Build and Run

```bash
mvn clean package -DskipTests
java -jar target/ecom-api-gateway-0.0.1-SNAPSHOT.jar
```

## Docker

```bash
docker build -t ecom-api-gateway .
docker run -p 8080:8080 ecom-api-gateway
```

## Actuator Endpoints

- Health: http://localhost:8080/actuator/health
- Info: http://localhost:8080/actuator/info
- Gateway: http://localhost:8080/actuator/gateway
