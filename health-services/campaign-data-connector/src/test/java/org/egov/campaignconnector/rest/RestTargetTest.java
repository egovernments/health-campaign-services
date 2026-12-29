package org.egov.campaignconnector.rest;

import org.egov.campaignconnector.ProfileLoaderTest;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Code;
import org.egov.campaignconnector.destination.PlacedValue;
import org.egov.campaignconnector.model.AggregateRow;
import org.egov.campaignconnector.model.Campaign;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RestTargetTest {

    private static final Profile PROFILE = ProfileLoaderTest.profile("one");

    private static RestTarget target(String problems) {
        return new RestTarget(PROFILE, new RestOptions(new RestOptions.Request("POST", "/"), null, null, null, null,
                Map.of("site", "{boundary}", "what", "{indicator}", "name", "{ourIndicator}", "area", "{boundary.area-name}", "n", "{value}"),
                null, problems, null, null, null), null);
    }

    private static PlacedValue value(String indicator, String code) {
        return new PlacedValue(new AggregateRow(indicator, "T1", "1", BigDecimal.TEN), new Campaign("one", "C1", "VISIT", LocalDate.EPOCH, null, Map.of()),
                new Code("S1", Map.of("area-name", "North")), new Code(code, Map.of()), "202606", "10");
    }

    @Test
    void findsTheRejectedValuesInAnyShape() {
        RestTarget target = target("errors");
        assertThat(target.problems("{\"errors\":[\"bad site\"]}")).containsExactly("bad site");
        assertThat(target.problems("{\"errors\":{\"row1\":\"bad site\"}}")).singleElement().asString().contains("bad site");
        assertThat(target.problems("{\"errors\":2}")).containsExactly("2");
        for (String none : new String[]{"{}", "{\"errors\":0}", "{\"errors\":false}", "{\"errors\":null}", "{\"errors\":[]}", "{\"errors\":{}}", "{\"errors\":\"\"}"}) {
            assertThat(target.problems(none)).as(none).isEmpty();
        }
    }

    @Test
    void twoIndicatorsWithOneTargetCodeClash() {
        RestTarget target = target(null);
        assertThat(target.place(value("A", "X"))).isEqualTo(target.place(value("B", "X"))).isNotEqualTo(target.place(value("B", "Y")));
        assertThat(target.payload(value("A", "X"))).containsEntry("name", "A").containsEntry("area", "North").containsEntry("n", BigDecimal.TEN);
    }
}
