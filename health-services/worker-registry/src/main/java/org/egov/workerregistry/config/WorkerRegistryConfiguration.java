package org.egov.workerregistry.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WorkerRegistryConfiguration {

    // ID Generation
    @Value("${egov.idgen.host}")
    private String idgenHost;

    @Value("${egov.idgen.path}")
    private String idgenPath;

    @Value("${egov.idgen.name.worker.id}")
    private String idgenName;

    // State-level tenant
    @Value("${state.level.tenant.id}")
    private String stateLevelTenantId;

    // Individual Service
    @Value("${individual.service.host:http://localhost:8084}")
    private String individualServiceHost;

    @Value("${individual.service.search.url:/individual/v1/_search}")
    private String individualServiceSearchUrl;

    @Value("${individual.service.search.limit:100}")
    private Integer individualServiceSearchLimit;

    @Value("${individual.validation.enabled:true}")
    private Boolean individualValidationEnabled;

    // Attendance log Kafka topic
    @Value("${attendance.log.kafka.first.signature.topic}")
    private String firstAttendanceLogTopic;

    // MDMS v2 search, used for the tenant's payment field patterns
    @Value("${egov.mdms.host}")
    private String mdmsHost;

    @Value("${egov.mdms.v2.search.endpoint:egov-mdms-service/v2/_search}")
    private String mdmsV2SearchEndpoint;

    @Value("${worker.payment.field.schema.code:HCM-ADMIN-CONSOLE.schemas}")
    private String paymentFieldSchemaCode;

    @Value("${worker.payment.field.schema.name:user-microplan-ingestion}")
    private String paymentFieldSchemaName;

    @Value("${worker.payment.field.cache.ttl.seconds:300}")
    private Long paymentFieldCacheTtlSeconds;
}