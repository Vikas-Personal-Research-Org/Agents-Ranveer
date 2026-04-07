package com.ecom.order.event;

import com.ecom.order.client.dto.OrderEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
public class OrderEventProducer {

    private static final Logger logger = LoggerFactory.getLogger(OrderEventProducer.class);

    public static final String TOPIC_ORDER_EVENTS = "order-events";
    public static final String TOPIC_ORDER_NOTIFICATIONS = "order-notifications";

    private final KafkaTemplate<String, OrderEvent> kafkaTemplate;

    public OrderEventProducer(KafkaTemplate<String, OrderEvent> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void publishOrderEvent(OrderEvent event) {
        kafkaTemplate.send(TOPIC_ORDER_EVENTS, String.valueOf(event.orderId()), event)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        logger.error("Failed to publish order event for order {}: {}",
                                event.orderId(), ex.getMessage());
                    } else {
                        logger.info("Published order event for order {} to topic {}",
                                event.orderId(), TOPIC_ORDER_EVENTS);
                    }
                });
    }

    public void publishNotificationEvent(OrderEvent event) {
        kafkaTemplate.send(TOPIC_ORDER_NOTIFICATIONS, String.valueOf(event.orderId()), event)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        logger.error("Failed to publish notification event for order {}: {}",
                                event.orderId(), ex.getMessage());
                    } else {
                        logger.info("Published notification event for order {} to topic {}",
                                event.orderId(), TOPIC_ORDER_NOTIFICATIONS);
                    }
                });
    }
}
