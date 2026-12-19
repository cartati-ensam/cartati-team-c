package com.cartati.issuer.reconciliation.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.cartati.issuer.reconciliation.messaging.ClearingFileReadyEvent;

/**
 * The queue of clearing.file.ready and its dead-letter queue (contracts/events/README.md).
 * Both exchanges are declared here too, with the same settings as everywhere (topic, durable): declaring an
 * identical exchange twice changes nothing, and this module does not depend on the RabbitMQ configuration of
 * the authorization module. The JSON converter and the 3 attempts are common to the whole service.
 */
@Configuration
public class ClearingRabbitConfig {

    private static final String DEAD_LETTER_EXCHANGE = "cartati.dlx";

    @Bean
    public TopicExchange clearingExchange() {
        return new TopicExchange(ClearingFileReadyEvent.EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange clearingDeadLetterExchange() {
        return new TopicExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue clearingFileReadyQueue() {
        return QueueBuilder.durable(ClearingFileReadyEvent.QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(ClearingFileReadyEvent.DEAD_LETTER_QUEUE)
                .build();
    }

    @Bean
    public Queue clearingFileReadyDeadLetterQueue() {
        return QueueBuilder.durable(ClearingFileReadyEvent.DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding clearingFileReadyBinding() {
        return BindingBuilder.bind(clearingFileReadyQueue()).to(clearingExchange()).with(ClearingFileReadyEvent.TYPE);
    }

    @Bean
    public Binding clearingFileReadyDeadLetterBinding() {
        return BindingBuilder.bind(clearingFileReadyDeadLetterQueue()).to(clearingDeadLetterExchange())
                .with(ClearingFileReadyEvent.DEAD_LETTER_QUEUE);
    }
}
