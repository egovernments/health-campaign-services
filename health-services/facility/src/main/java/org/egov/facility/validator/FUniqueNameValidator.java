package org.egov.facility.validator;

import lombok.extern.slf4j.Slf4j;
import org.egov.common.exception.InvalidTenantIdException;
import org.egov.common.models.Error;
import org.egov.common.models.facility.Facility;
import org.egov.common.models.facility.FacilityBulkRequest;
import org.egov.common.validator.Validator;
import org.egov.facility.repository.FacilityRepository;
import org.egov.facility.service.OutsideHouseholdTypeService;
import org.egov.tracer.model.CustomException;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.egov.common.utils.CommonUtils.getTenantId;
import static org.egov.common.utils.CommonUtils.populateErrorDetails;
import static org.egov.common.utils.ValidatorUtils.getErrorForInvalidTenantId;

/**
 * Rejects a new facility whose name (spaces around it ignored) another undeleted facility already has, or another
 * facility of the same request, like the Excel upload does for Active facilities. Sites are left out: their names
 * repeat by design, and the upload tells them apart by type, category, boundary and name.
 */
@Component
@Order(value = 7)
@Slf4j
public class FUniqueNameValidator implements Validator<FacilityBulkRequest, Facility> {

    static final String DUPLICATE_NAME = "DUPLICATE_FACILITY_NAME";

    private final FacilityRepository facilityRepository;
    private final OutsideHouseholdTypeService outsideHouseholdTypeService;

    public FUniqueNameValidator(FacilityRepository facilityRepository, OutsideHouseholdTypeService outsideHouseholdTypeService) {
        this.facilityRepository = facilityRepository;
        this.outsideHouseholdTypeService = outsideHouseholdTypeService;
    }

    @Override
    public Map<Facility, List<Error>> validate(FacilityBulkRequest request) {
        Map<Facility, List<Error>> errorDetailsMap = new HashMap<>();
        if (request.getFacilities() == null || request.getFacilities().isEmpty()) {
            return errorDetailsMap;
        }
        String tenantId = getTenantId(request.getFacilities());
        List<String> siteTypes = outsideHouseholdTypeService.getTypes(tenantId);
        Map<String, List<Facility>> facilitiesByName = new LinkedHashMap<>();
        for (Facility facility : request.getFacilities()) {
            String name = facility.getName() == null ? "" : facility.getName().trim();
            if (!name.isEmpty() && !isSite(facility, siteTypes)) {
                facilitiesByName.computeIfAbsent(name, key -> new ArrayList<>()).add(facility);
            }
        }
        if (facilitiesByName.isEmpty()) {
            return errorDetailsMap;
        }
        Map<String, List<Facility>> savedByName;
        try {
            savedByName = facilityRepository.findUndeletedByNames(tenantId, new ArrayList<>(facilitiesByName.keySet()), siteTypes)
                    .stream().collect(Collectors.groupingBy(saved -> saved.getName().trim()));
        } catch (InvalidTenantIdException exception) {
            facilitiesByName.values().forEach(facilities -> facilities.forEach(facility ->
                    populateErrorDetails(facility, getErrorForInvalidTenantId(tenantId, exception), errorDetailsMap)));
            return errorDetailsMap;
        }
        facilitiesByName.forEach((name, facilities) -> {
            List<Facility> saved = savedByName.getOrDefault(name, List.of());
            for (Facility facility : facilities) {
                // a resend of an already saved facility (same clientReferenceId) is the same facility, not a second one
                boolean takenBySaved = saved.stream().anyMatch(record -> !isSameRecord(record, facility));
                if (facilities.size() > 1 || takenBySaved) {
                    populateErrorDetails(facility, error(name), errorDetailsMap);
                }
            }
        });
        log.info("facility name validation completed, facilities with a name already in use: {}", errorDetailsMap.size());
        return errorDetailsMap;
    }

    private static boolean isSite(Facility facility, List<String> siteTypes) {
        return facility.getUsage() != null && siteTypes.contains(facility.getUsage().trim().toUpperCase(Locale.ROOT));
    }

    private static boolean isSameRecord(Facility saved, Facility facility) {
        return facility.getClientReferenceId() != null && Objects.equals(saved.getClientReferenceId(), facility.getClientReferenceId());
    }

    private static Error error(String name) {
        String message = "Facility name " + name + " already exists";
        return Error.builder().errorMessage(message).errorCode(DUPLICATE_NAME).type(Error.ErrorType.NON_RECOVERABLE)
                .exception(new CustomException(DUPLICATE_NAME, message)).build();
    }
}
