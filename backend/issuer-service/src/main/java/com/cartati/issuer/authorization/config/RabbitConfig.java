package com.cartati.issuer.authorization.config;

import java.util.Map;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.boot.autoconfigure.amqp.RabbitRetryTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.cartati.issuer.authorization.exception.InvalidEventException;
import com.cartati.issuer.authorization.messaging.CardOperationRecordedEvent;
import com.cartati.issuer.authorization.messaging.CardStatusChangedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * RabbitMQ for the authorization module (CFL-157, contracts/events/README.md).
 *
 * <ul>
 *   <li>Consumer of card.status.changed: declares its queue issuer-service.card.status.changed, bound to the
 *       exchange "cards". The exchange is declared here too, with the same settings as its producer
 *       card-service (topic, durable), so the binding works whichever service starts first.</li>
 *   <li>Dead letters: a message that failed its 3 attempts goes to the exchange cartati.dlx (topic, durable)
 *       with the routing key {@code <queue>.dlq}, into the queue {@code <queue>.dlq}, to inspect by hand.
 *       Same settings as card-service: RabbitMQ refuses a queue or exchange declared with other ones.</li>
 *   <li>An invalid message (unreadable JSON, missing field) is not retried: it goes to the dead-letter queue
 *       at once. Only a passing failure (the database is busy...) is worth 3 attempts.</li>
 *   <li>Producer of card.operation.recorded (CFL-158): declares its exchange "issuer" (topic, durable), the
 *       same settings card-service uses to bind its queue to it. The events leave through the outbox:
 *       scheduling runs the OutboxRelay.</li>
 * </ul>
 */
@Configuration
@EnableScheduling
public class RabbitConfig {

    public static final String DEAD_LETTER_EXCHANGE = "cartati.dlx";

    @Bean
    public TopicExchange cardsExchange() {
        return new TopicExchange(CardStatusChangedEvent.EXCHANGE, true, false);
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
    public Queue cardStatusChangedQueue() {
        return QueueBuilder.durable(CardStatusChangedEvent.QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(CardStatusChangedEvent.DEAD_LETTER_QUEUE)
                .build();
    }

    @Bean
    public Queue cardStatusChangedDeadLetterQueue() {
        return QueueBuilder.durable(CardStatusChangedEvent.DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding cardStatusChangedBinding() {
        return BindingBuilder.bind(cardStatusChangedQueue()).to(cardsExchange()).with(CardStatusChangedEvent.TYPE);
    }

    @Bean
    public Binding cardStatusChangedDeadLetterBinding() {
        return BindingBuilder.bind(cardStatusChangedDeadLetterQueue()).to(deadLetterExchange())
                .with(CardStatusChangedEvent.DEAD_LETTER_QUEUE);
    }

    /**
     * JSON bodies read with Spring's ObjectMapper (ISO dates, unknown fields ignored). The target type comes
     * from the @RabbitListener parameter: card-service sends no Java type header.
     */
    @Bean
    public MessageConverter jsonMessageConverter(ObjectMapper json) {
        return new Jackson2JsonMessageConverter(json);
    }

    /**
     * Listener retries (application.yml: 3 attempts), except for a message that can never succeed:
     * unreadable JSON or an event that breaks its schema. Those go to the dead-letter queue at once.
     */
    @Bean
    public RabbitRetryTemplateCustomizer noRetryForInvalidMessages(RabbitProperties properties) {
        int maxAttempts = properties.getListener().getSimple().getRetry().getMaxAttempts();
        return (target, template) -> {
            if (target == RabbitRetryTemplateCustomizer.Target.LISTENER) {
                template.setRetryPolicy(new SimpleRetryPolicy(maxAttempts, Map.of(
                        InvalidEventException.class, false,
                        MessageConversionException.class, false), true, true));
            }
        };
    }
}
