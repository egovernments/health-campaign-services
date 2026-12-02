package org.egov.project.repository.rowmapper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.egov.common.contract.models.AuditDetails;
import org.egov.common.models.core.AdditionalFields;
import org.egov.common.models.project.TaskResource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

import java.sql.ResultSet;
import java.sql.SQLException;

@Component
public class TaskResourceRowMapper implements RowMapper<TaskResource> {

    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

    @Override
    public TaskResource mapRow(ResultSet resultSet, int i) throws SQLException {
        try {
            return TaskResource.builder()
                    .id(resultSet.getString("id"))
                    .isDeleted(resultSet.getBoolean("isDeleted"))
                    .tenantId(resultSet.getString("tenantId"))
                    .taskId(resultSet.getString("taskId"))
                    .productVariantId(resultSet.getString("productVariantId"))
                    .quantity(resultSet.getDouble("quantity"))
                    .isDelivered(resultSet.getBoolean("isDelivered"))
                    .deliveryComment(resultSet.getString("reasonIfNotDelivered"))
                    .clientReferenceId(resultSet.getString("clientReferenceId"))
                    .auditDetails(AuditDetails.builder()
                            .createdBy(resultSet.getString("createdBy"))
                            .createdTime(resultSet.getLong("createdTime"))
                            .lastModifiedBy(resultSet.getString("lastModifiedBy"))
                            .lastModifiedTime(resultSet.getLong("lastModifiedTime"))
                            .build())
                    .additionalFields(resultSet.getString("additionalDetails") == null ? null : objectMapper
                            .readValue(resultSet.getString("additionalDetails"), AdditionalFields.class))
                    .build();
        } catch (
                JacksonException e) {
            throw new SQLException(e);
        }
    }
}
