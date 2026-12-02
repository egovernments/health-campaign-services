package org.egov.household.repository.rowmapper;

import java.sql.ResultSet;
import java.sql.SQLException;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.egov.common.contract.models.AuditDetails;
import org.egov.common.models.core.AdditionalFields;
import org.egov.common.models.household.HouseholdMember;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

@Component
public class HouseholdMemberRowMapper implements RowMapper<HouseholdMember> {
    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

    @Override
    public HouseholdMember mapRow(ResultSet resultSet, int i) throws SQLException {
        try {
            AuditDetails auditDetails = AuditDetails.builder()
                    .createdBy(resultSet.getString("createdBy"))
                    .createdTime(resultSet.getLong("createdTime"))
                    .lastModifiedBy(resultSet.getString("lastModifiedBy"))
                    .lastModifiedTime(resultSet.getLong("lastModifiedTime"))
                    .build();
            AuditDetails clientAuditDetails = AuditDetails.builder()
                    .createdTime(resultSet.getLong("clientCreatedTime"))
                    .createdBy(resultSet.getString("clientCreatedBy"))
                    .lastModifiedTime(resultSet.getLong("clientLastModifiedTime"))
                    .lastModifiedBy(resultSet.getString("clientLastModifiedBy"))
                    .build();
            return HouseholdMember.builder()
                    .id(resultSet.getString("id"))
                    .householdId(resultSet.getString("householdId"))
                    .clientReferenceId(resultSet.getString("clientReferenceId"))
                    .householdClientReferenceId(resultSet.getString("householdClientReferenceId"))
                    .individualClientReferenceId(resultSet.getString("individualClientReferenceId"))
                    .individualId(resultSet.getString("individualId"))
                    .tenantId(resultSet.getString("tenantId"))
                    .isHeadOfHousehold(resultSet.getBoolean("isHeadOfHousehold"))
                    .additionalFields(resultSet.getString("additionalDetails") == null ? null : objectMapper.readValue(resultSet
                            .getString("additionalDetails"), AdditionalFields.class))
                    .isDeleted(resultSet.getBoolean("isDeleted"))
                    .rowVersion(resultSet.getInt("rowVersion"))
                    .auditDetails(auditDetails)
                    .clientAuditDetails(clientAuditDetails)
                    .build();
        } catch (JacksonException e) {
            throw new SQLException(e);
        }

    }
}
