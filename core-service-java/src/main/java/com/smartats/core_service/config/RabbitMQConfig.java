package com.smartats.core_service.config;

import org.springframework.amqp.core.Queue;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String RESUME_QUEUE = "resume.parse.queue";
    /** Message header carrying the HTTP request ID to the Python worker (for its logs). */
    public static final String REQUEST_ID_HEADER = "x-request-id";

    // Creates a durable queue in RabbitMQ (survives broker restarts)
    @Bean
    public Queue resumeQueue() {
        return new Queue(RESUME_QUEUE, true);
    }

    // Automatically converts Java Maps/Objects to JSON so Python can read them easily
    @Bean
    public MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
