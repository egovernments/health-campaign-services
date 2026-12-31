package org.egov.dedupe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DedupeApplication {
    public static void main(String[] args) {
        SpringApplication.run(DedupeApplication.class, args);
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "dedupe.jobs-enabled", matchIfMissing = true)
    static class Jobs {
    }
}
