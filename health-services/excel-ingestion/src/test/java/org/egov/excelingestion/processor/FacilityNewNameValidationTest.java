package org.egov.excelingestion.processor;

import org.egov.excelingestion.config.ProcessingConstants;
import org.egov.excelingestion.config.ValidationConstants;
import org.egov.excelingestion.web.models.ValidationError;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A new Active facility may not take the name of a facility already listed (the facility service would refuse it). */
class FacilityNewNameValidationTest {

    private static Map<String, Object> row(int rowNumber, String name, String usage, String facilityCode) {
        Map<String, Object> row = new HashMap<>();
        row.put("__actualRowNumber__", rowNumber);
        row.put(ProcessingConstants.FACILITY_NAME_COLUMN_KEY, name);
        row.put(ProcessingConstants.FACILITY_USAGE_COLUMN_KEY, usage);
        row.put(ProcessingConstants.FACILITY_CODE_COLUMN_KEY, facilityCode);
        return row;
    }

    private static List<ValidationError> run(List<Map<String, Object>> rows) {
        List<ValidationError> errors = new ArrayList<>();
        FacilityValidationProcessor.validateNewFacilityNames(rows, errors, Map.of());
        return errors;
    }

    @Test
    void aNewActiveRowTakingTheNameOfAListedInactiveFacilityIsAnError() {
        List<ValidationError> errors = run(List.of(
                row(3, "PHC A", "Inactive", "F-1"),
                row(4, " PHC A ", "Active", null)));

        assertEquals(1, errors.size(), errors.toString());
        assertEquals(4, errors.get(0).getRowNumber());
        assertEquals(ProcessingConstants.FACILITY_NAME_COLUMN_KEY, errors.get(0).getColumnName());
        assertEquals(ValidationConstants.DEFAULT_FACILITY_NAME_ALREADY_IN_SHEET, errors.get(0).getErrorDetails());
    }

    @Test
    void aNewInactiveRowTakingAListedNameIsNotAnError() {
        // project-factory keeps the listed row and does not create the new Inactive one
        assertTrue(run(List.of(row(3, "PHC A", "Inactive", "F-1"), row(4, "PHC A", "Inactive", null))).isEmpty());
    }

    @Test
    void listedFacilitiesSharingANameAreNotErrorsHere() {
        assertTrue(run(List.of(row(3, "PHC A", "Inactive", "F-1"), row(4, "PHC A", "Active", "F-2"))).isEmpty());
    }

    @Test
    void newRowsWithNamesNotListedAreNotErrors() {
        assertTrue(run(List.of(row(3, "PHC A", "Active", "F-1"), row(4, "PHC B", "Active", null),
                row(5, "PHC B", "Inactive", null))).isEmpty());
    }

    @Test
    void isLeftToTheUniqueNameCheckWhenAnotherActiveRowHasTheName() {
        // The listed row is Active too: the schema's unique-name check reports both rows, so no second message here
        assertTrue(run(List.of(row(3, "PHC A", "Active", "F-1"), row(4, "PHC A", "Active", null))).isEmpty());
    }

    @Test
    void rowsWithoutANameAreLeftToTheOtherChecks() {
        assertTrue(run(List.of(row(3, null, "Active", null), row(4, " ", "Active", "F-1"))).isEmpty());
    }
}
