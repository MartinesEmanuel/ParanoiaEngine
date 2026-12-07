package com.paranoia.distributed;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MessagingConfig {
    static final String EXCHANGE = "paranoia.analysis.v2";
    static final String QUEUE = "paranoia.analysis.v2.jobs";
    static final String DLQ = "paranoia.analysis.v2.dead";
    static final String ROUTE = "analysis.requested";

    @Bean RabbitTemplateCustomizer mandatoryPublisherReturns() {
        return template -> {
            template.setMandatory(true);
            template.setReturnsCallback(returned -> { });
        };
    }

    @Bean DirectExchange analysisExchange() { return new DirectExchange(EXCHANGE, true, false); }
    @Bean DirectExchange deadExchange() { return new DirectExchange(EXCHANGE + ".dead", true, false); }
    @Bean Queue analysisQueue() {
        return new Queue(QUEUE, true, false, false,
            java.util.Map.of("x-queue-type", "quorum", "x-delivery-limit", 5,
                "x-dead-letter-exchange", EXCHANGE + ".dead", "x-dead-letter-routing-key", ROUTE));
    }
    @Bean Queue deadQueue() {
        return new Queue(DLQ, true, false, false, java.util.Map.of("x-queue-type", "quorum"));
    }
    @Bean Binding jobBinding(Queue analysisQueue, DirectExchange analysisExchange) {
        return BindingBuilder.bind(analysisQueue).to(analysisExchange).with(ROUTE);
    }
    @Bean Binding deadBinding(Queue deadQueue, DirectExchange deadExchange) {
        return BindingBuilder.bind(deadQueue).to(deadExchange).with(ROUTE);
    }
}
