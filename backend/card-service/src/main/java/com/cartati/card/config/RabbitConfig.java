package com.cartati.card.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.cartati.card.messaging.CardEventPublisher;
import com.cartati.card.messaging.CardOperationRecordedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * RabbitMQ for card-service (contracts/events/README.md).
 *
 * <ul>
 *   <li>Producer of card.status.changed: declares its exchange "cards". Each consumer declares its own queue
 *       (issuer-service: issuer-service.card.status.changed).</li>
 *   <li>Consumer of card.operation.recorded (CFL-77): declares its queue card-service.card.operation.recorded,
 *       bound to the exchange "issuer". The exchange is declared here too, with the same settings as its
 *       producer (topic, durable), so the binding works whichever service starts first.</li>
 *   <li>Dead letters: a message that failed its 3 attempts goes to the exchange cartati.dlx (topic, durable)
 *       with the routing key {@code <queue>.dlq}, into the queue {@code <queue>.dlq}, to inspect by hand.</li>
 * </ul>
 * Scheduling runs the OutboxRelay.
 */
@Configuration
@EnableScheduling
public class RabbitConfig {

    public static final String DEAD_LETTER_EXCHANGE = "cartati.dlx";
    public static final String OPERATION_RECORDED_DLQ = CardOperationRecordedEvent.QUEUE + ".dlq";

    @Bean
    public TopicExchange cardsExchange() {
        return new TopicExchange(CardEventPublisher.CARDS_EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange issuerExchange() {
        return new TopicExchange(CardOperationRecordedEvent.EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange deadLetterExchange() {
        return new TopicExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue operationRecordedQueue() {
        return QueueBuilder.durable(CardOperationRecordedEvent.QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(OPERATION_RECORDED_DLQ)
                .build();
    }

    @Bean
    public Queue operationRecordedDeadLetterQueue() {
        return QueueBuilder.durable(OPERATION_RECORDED_DLQ).build();
    }

    @Bean
    public Binding operationRecordedBinding() {
        return BindingBuilder.bind(operationRecordedQueue()).to(issuerExchange()).with(CardOperationRecordedEvent.TYPE);
    }

    @Bean
    public Binding operationRecordedDeadLetterBinding() {
        return BindingBuilder.bind(operationRecordedDeadLetterQueue()).to(deadLetterExchange())
                .with(OPERATION_RECORDED_DLQ);
    }

    /**
     * JSON bodies read with Spring's ObjectMapper (ISO dates, unknown fields ignored). The target type comes
     * from the @RabbitListener parameter. The OutboxRelay sends ready-made messages and is not affected.
     */
    @Bean
    public MessageConverter jsonMessageConverter(ObjectMapper json) {
        return new Jackson2JsonMessageConverter(json);
    }
}
