package org.egov.servicerequest;


import org.egov.common.utils.MultiStateInstanceUtil;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@Import({ Boot4TracerConfiguration.class, MultiStateInstanceUtil.class })
@SpringBootApplication
public class ServiceRequestApplication {

    public static void main(String[] args) {
        SpringApplication.run(ServiceRequestApplication.class, args);
    }

}
