package org.egov.common.tracer;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.spring.kafka.v2_7.SpringKafkaTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;

/** Retained OTel listener processing, ported because the original class is package-private. */
final class Boot4KafkaListenerContainerFactoryPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<OpenTelemetry> openTelemetryProvider;

    Boot4KafkaListenerContainerFactoryPostProcessor(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        this.openTelemetryProvider = openTelemetryProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof ConcurrentKafkaListenerContainerFactory)) {
            return bean;
        }
        ConcurrentKafkaListenerContainerFactory<?, ?> listenerContainerFactory =
                (ConcurrentKafkaListenerContainerFactory<?, ?>) bean;
        SpringKafkaTelemetry springKafkaTelemetry = SpringKafkaTelemetry.create(openTelemetryProvider.getObject());
        listenerContainerFactory.setBatchInterceptor(springKafkaTelemetry.createBatchInterceptor());
        listenerContainerFactory.setRecordInterceptor(springKafkaTelemetry.createRecordInterceptor());
        return listenerContainerFactory;
    }
}
