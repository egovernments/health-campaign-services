package org.egov.facility.validator;

import org.egov.common.models.Error;
import org.egov.common.models.facility.Facility;
import org.egov.common.models.facility.FacilityBulkRequest;
import org.egov.facility.repository.FacilityRepository;
import org.egov.facility.service.OutsideHouseholdTypeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A new facility may not take a name an undeleted facility already has (sites left out). */
@ExtendWith(MockitoExtension.class)
class FUniqueNameValidatorTest {

    @Mock
    private FacilityRepository facilityRepository;
    @Mock
    private OutsideHouseholdTypeService outsideHouseholdTypeService;

    private FUniqueNameValidator validator;

    @BeforeEach
    void setUp() {
        lenient().when(outsideHouseholdTypeService.getTypes(any())).thenReturn(List.of("OUTSIDE_HOUSEHOLD_PLACES"));
        validator = new FUniqueNameValidator(facilityRepository, outsideHouseholdTypeService);
    }

    private static Facility facility(String name, String usage, String clientReferenceId) {
        return Facility.builder().tenantId("dev").name(name).usage(usage).clientReferenceId(clientReferenceId).build();
    }

    private Set<String> rejectedNames(Facility... facilities) {
        Map<Facility, List<Error>> errors = validator.validate(FacilityBulkRequest.builder().facilities(List.of(facilities)).build());
        errors.values().forEach(list -> list.forEach(error -> assertEquals(FUniqueNameValidator.DUPLICATE_NAME, error.getErrorCode())));
        return errors.keySet().stream().map(Facility::getClientReferenceId).collect(Collectors.toSet());
    }

    @Test
    void rejectsANameAnUndeletedFacilityAlreadyHas() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), eq(List.of("PHC Ward 1")), anyList()))
                .thenReturn(List.of(facility("PHC Ward 1", "Storing Resource", "saved-1")));

        assertEquals(Set.of("new-1"), rejectedNames(facility("PHC Ward 1", "Storing Resource", "new-1")));
    }

    @Test
    void comparesNamesWithoutTheSpacesAroundThem() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), eq(List.of("PHC Ward 1")), anyList()))
                .thenReturn(List.of(facility(" PHC Ward 1 ", "Storing Resource", "saved-1")));

        assertEquals(Set.of("new-1"), rejectedNames(facility("  PHC Ward 1", "Storing Resource", "new-1")));
    }

    @Test
    void acceptsANameNoOtherFacilityHas() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), anyList(), anyList())).thenReturn(List.of());

        assertTrue(rejectedNames(facility("PHC Ward 2", "Storing Resource", "new-1")).isEmpty());
    }

    @Test
    void acceptsAResendOfTheSavedFacility() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), anyList(), anyList()))
                .thenReturn(List.of(facility("PHC Ward 1", "Storing Resource", "same-1")));

        assertTrue(rejectedNames(facility("PHC Ward 1", "Storing Resource", "same-1")).isEmpty());
    }

    @Test
    void rejectsANameWithoutClientReferenceIdWhenItIsTaken() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), anyList(), anyList()))
                .thenReturn(List.of(facility("PHC Ward 1", "Storing Resource", null)));

        Map<Facility, List<Error>> errors = validator.validate(FacilityBulkRequest.builder()
                .facilities(List.of(facility("PHC Ward 1", "Storing Resource", null))).build());

        assertEquals(1, errors.size());
    }

    @Test
    void rejectsEveryFacilityOfTheRequestThatSharesAName() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), anyList(), anyList())).thenReturn(List.of());

        assertEquals(Set.of("new-1", "new-2"), rejectedNames(facility("PHC Ward 1", "Storing Resource", "new-1"),
                facility("PHC Ward 1 ", "Storing Resource", "new-2"), facility("PHC Ward 3", "Storing Resource", "new-3")));
    }

    @Test
    void leavesSitesOut() throws Exception {
        assertTrue(rejectedNames(facility("Primary School", "outside_household_places", "site-1"),
                facility("Primary School", "OUTSIDE_HOUSEHOLD_PLACES", "site-2")).isEmpty());
        verify(facilityRepository, never()).findUndeletedByNames(any(), anyList(), anyList());
    }

    @Test
    void passesTheSiteTypesSoSavedSitesAreLeftOutOfTheLookup() throws Exception {
        when(facilityRepository.findUndeletedByNames(eq("dev"), eq(List.of("Primary School")), eq(List.of("OUTSIDE_HOUSEHOLD_PLACES"))))
                .thenReturn(List.of());

        assertTrue(rejectedNames(facility("Primary School", "Storing Resource", "new-1")).isEmpty());
    }

    @Test
    void ignoresFacilitiesWithoutAName() throws Exception {
        assertTrue(rejectedNames(facility(" ", "Storing Resource", "new-1")).isEmpty());
        verify(facilityRepository, never()).findUndeletedByNames(any(), anyList(), anyList());
    }
}
