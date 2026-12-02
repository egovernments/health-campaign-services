package org.egov.transformer.boundary;

import tools.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class BoundaryNode {
    private String id;
    private String tenantId;
    private String code;
    private JsonNode geometry;
}
