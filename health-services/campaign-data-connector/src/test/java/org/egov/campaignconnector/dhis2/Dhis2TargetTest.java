package org.egov.campaignconnector.dhis2;

import org.egov.campaignconnector.destination.Comparison;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Dhis2TargetTest {

    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void comparisonForgivesFilledInCombosAndZerosDhis2Drops() {
        DataValue sent = new DataValue("d", "p", "o", null, null, "5", "X"), zero = new DataValue("d", "p", "o2", null, null, "0", "X"),
                lost = new DataValue("d", "p", "o3", null, null, "2", "X");
        Comparison c = Dhis2Target.compare(List.of(sent, zero, lost), List.of(new DataValue("d", "p", "o", "another", "def", "8", null), new DataValue("d", "p", "o", "def", "def", "5.0", null),
                new DataValue("d", "p", "o", "other", "def", "9", null)), "def");
        assertThat(c.matched()).isEqualTo(1);
        assertThat(c.zerosNotStored()).isEqualTo(1);
        assertThat(c.missing()).hasSize(1);
    }

    @Test
    void onlyDhis2sOwnYesCountsAsAccepted() {
        assertThat(ImportResult.of(JSON.readTree("{\"response\":{\"status\":\"SUCCESS\",\"importCount\":{\"ignored\":3}}}")).toSendResult().problems()).isEmpty();
        assertThat(ImportResult.of(JSON.readTree("{}")).toSendResult().problems()).isNotEmpty();
        assertThat(ImportResult.of(JSON.readTree("{\"message\":\"proxy says no\"}")).toSendResult().problems()).isNotEmpty();
    }
}
