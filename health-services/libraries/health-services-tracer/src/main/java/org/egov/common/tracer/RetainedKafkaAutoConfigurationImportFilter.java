package org.egov.common.tracer;

import org.springframework.boot.autoconfigure.AutoConfigurationImportFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationMetadata;

/** Replace only the retained Kafka configuration that refers to removed Boot APIs. */
public final class RetainedKafkaAutoConfigurationImportFilter implements AutoConfigurationImportFilter {

    private static final String ORIGINAL_CONFIGURATION =
            "io.opentelemetry.instrumentation.spring.autoconfigure.instrumentation.kafka.KafkaInstrumentationAutoConfiguration";

    @Override
    public boolean[] match(String[] autoConfigurationClasses, AutoConfigurationMetadata autoConfigurationMetadata) {
        boolean[] matches = new boolean[autoConfigurationClasses.length];
        for (int index = 0; index < autoConfigurationClasses.length; index++) {
            matches[index] = !ORIGINAL_CONFIGURATION.equals(autoConfigurationClasses[index]);
        }
        return matches;
    }
}
