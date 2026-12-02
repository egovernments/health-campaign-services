package org.egov.referralmanagement;


import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@EnableCaching
@Import({ Boot4TracerConfiguration.class })
public class ReferralManagementApplication
{
    public static void main(String[] args) throws Exception {
        SpringApplication.run(ReferralManagementApplication.class, args);
    }
}
