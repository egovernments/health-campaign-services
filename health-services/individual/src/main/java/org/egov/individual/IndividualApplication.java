package org.egov.individual;

import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Import;

@Import({ Boot4TracerConfiguration.class })
@SpringBootApplication
@EnableCaching
public class IndividualApplication {
    public static void main(String[] args) throws Exception {
        SpringApplication.run(IndividualApplication.class, args);
    }
}
