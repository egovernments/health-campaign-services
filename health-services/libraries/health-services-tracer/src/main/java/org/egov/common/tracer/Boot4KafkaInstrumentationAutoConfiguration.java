package org.egov.common.tracer;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.kafkaclients.v2_6.KafkaTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Boot 4 API port of the retained OpenTelemetry 2.1.0-alpha Kafka configuration.
 * Register through AutoConfiguration.imports only. A component stereotype would
 * expose this class to service-wide scans before the OpenTelemetry beans exist.
 */
@ConditionalOnBean(OpenTelemetry.class)
@ConditionalOnClass({KafkaTemplate.class, ConcurrentKafkaListenerContainerFactory.class})
@ConditionalOnProperty(name = "otel.instrumentation.kafka.enabled", matchIfMissing = true)
public class Boot4KafkaInstrumentationAutoConfiguration {

    @Bean
    DefaultKafkaProducerFactoryCustomizer otelKafkaProducerFactoryCustomizer(OpenTelemetry openTelemetry) {
        KafkaTelemetry kafkaTelemetry = KafkaTelemetry.create(openTelemetry);
        return producerFactory -> producerFactory.addPostProcessor(kafkaTelemetry::wrap);
    }

    @Bean
    static Boot4KafkaListenerContainerFactoryPostProcessor otelKafkaListenerContainerFactoryBeanPostProcessor(
            ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        return new Boot4KafkaListenerContainerFactoryPostProcessor(openTelemetryProvider);
    }
}
