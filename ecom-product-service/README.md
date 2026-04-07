# ecom-product-service

Product catalog and category management microservice for the e-commerce platform.

## Tech Stack

- Java 21, Spring Boot 3.4.1, Spring Cloud 2024.0.0
- Spring Data JPA with H2 (in-memory)
- Eureka Client for service discovery
- SpringDoc OpenAPI for API documentation

## Port

**8081**

## API Endpoints

### Products

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/api/products` | Create a product |
| GET | `/api/products` | Get all products |
| GET | `/api/products/{id}` | Get product by ID |
| PUT | `/api/products/{id}` | Update product |
| DELETE | `/api/products/{id}` | Delete product |
| GET | `/api/products/search?keyword=X` | Search products |
| GET | `/api/products/category/{categoryId}` | Get products by category |
| GET | `/api/products/filter?minPrice=X&maxPrice=Y` | Filter by price range |

### Categories

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/api/categories` | Create a category |
| GET | `/api/categories` | Get all categories |
| GET | `/api/categories/{id}` | Get category by ID |
| PUT | `/api/categories/{id}` | Update category |
| DELETE | `/api/categories/{id}` | Delete category |

## Build and Run

```bash
mvn clean package
java -jar target/ecom-product-service-0.0.1-SNAPSHOT.jar
```

## Access Points

- Swagger UI: http://localhost:8081/swagger-ui.html
- H2 Console: http://localhost:8081/h2-console
- Actuator Health: http://localhost:8081/actuator/health
