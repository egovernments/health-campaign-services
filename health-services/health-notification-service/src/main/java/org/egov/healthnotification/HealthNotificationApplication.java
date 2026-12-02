package org.egov.healthnotification;

import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@Import({ Boot4TracerConfiguration.class })
@SpringBootApplication
@EnableScheduling
public class HealthNotificationApplication {
    public static void main(String[] args) throws Exception {
        SpringApplication.run(HealthNotificationApplication.class, args);
    }
}
