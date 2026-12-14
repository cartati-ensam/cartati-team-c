package com.cartati.card.config;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.cartati.card.messaging.CardEventPublisher;

/**
 * RabbitMQ for card-service (contracts/events/README.md).
 * The producer declares its exchange; each consumer declares its own queue and binding
 * (issuer-auth-service: queue issuer-auth-service.card.status.changed).
 * Scheduling runs the OutboxRelay.
 */
@Configuration
@EnableScheduling
public class RabbitConfig {

    @Bean
    public TopicExchange cardsExchange() {
        return new TopicExchange(CardEventPublisher.CARDS_EXCHANGE, true, false);
    }
}
