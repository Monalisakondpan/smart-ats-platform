package com.smartats.core_service.config;

import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String RESUME_QUEUE = "resume.parse.queue";
    /** Parked resumes that need a person (see resume-engine-python/replay_failed.py). */
    public static final String FAILED_QUEUE = "resume.parse.failed";
    /** RabbitMQ parks a message itself after this many deliveries that were never confirmed. */
    public static final int DELIVERY_LIMIT = 3;
    /** Message header carrying the HTTP request ID to the Python worker (for its logs). */
    public static final String REQUEST_ID_HEADER = "x-request-id";

    /*
     * Both services declare these queues, so they exist whichever starts first. RabbitMQ refuses a
     * declare whose settings differ from the existing queue: keep them identical to QUEUE_ARGUMENTS
     * in resume-engine-python/main.py (its test_queue_contract.py compares the two).
     */

    /** Declared before the main queue, because the main queue sends its dead messages here. */
    @Bean
    public Queue failedQueue() {
        return QueueBuilder.durable(FAILED_QUEUE).build();
    }

    /**
     * A quorum queue: stored safely on disk (survives broker restarts), and it counts how often each
     * message was handed out without being confirmed. After DELIVERY_LIMIT such deliveries, for
     * example a resume that crashes the worker every time, RabbitMQ moves it to FAILED_QUEUE.
     */
    @Bean
    public Queue resumeQueue() {
        return QueueBuilder.durable(RESUME_QUEUE)
                .quorum()
                .deliveryLimit(DELIVERY_LIMIT)
                .deadLetterExchange("")
                .deadLetterRoutingKey(FAILED_QUEUE)
                .build();
    }

    // Automatically converts Java Maps/Objects to JSON so Python can read them easily
    @Bean
    public MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
