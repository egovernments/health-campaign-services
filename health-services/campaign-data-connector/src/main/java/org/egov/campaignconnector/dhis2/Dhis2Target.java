package org.egov.campaignconnector.dhis2;

import org.egov.campaignconnector.destination.Comparison;
import org.egov.campaignconnector.destination.PlacedValue;
import org.egov.campaignconnector.destination.SendResult;
import org.egov.campaignconnector.destination.TargetSystem;
import org.egov.campaignconnector.destination.TargetValue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** DHIS2, through its aggregate data value API. */
final class Dhis2Target implements TargetSystem {

    private final Dhis2Client client;
    private final String campaignCombo;

    Dhis2Target(Dhis2Client client, String campaignCombo) {
        this.client = client;
        this.campaignCombo = campaignCombo;
    }

    @Override
    public Map<String, Object> payload(PlacedValue value) {
        return DataValue.of(value, campaignCombo).payload();
    }

    @Override
    public String place(PlacedValue value) {
        return DataValue.of(value, campaignCombo).key();
    }

    @Override
    public SendResult testSend(List<TargetValue> values) {
        return client.send(dataValues(values), true).toSendResult();
    }

    @Override
    public SendResult send(List<TargetValue> values) {
        return client.send(dataValues(values), false).toSendResult();
    }

    @Override
    public SendResult undo(List<TargetValue> values) {
        return client.delete(dataValues(values)).toSendResult();
    }

    @Override
    public Optional<Comparison> compare(List<TargetValue> sent) {
        List<DataValue> values = dataValues(sent);
        return Optional.of(compare(values, values.isEmpty() ? List.of() : client.read(values), values.isEmpty() ? null : client.defaultCombo()));
    }

    @Override
    public Map<String, String> check() {
        return Map.of("version", client.version(), "user", client.username());
    }

    private static List<DataValue> dataValues(List<TargetValue> values) {
        return values.stream().map(v -> DataValue.of(v.payload())).toList();
    }

    static Comparison compare(List<DataValue> sent, List<DataValue> stored, String defaultCombo) {
        Map<String, List<DataValue>> byPlace = new HashMap<>();
        stored.forEach(v -> byPlace.computeIfAbsent(v.place(), k -> new ArrayList<>()).add(v));
        int matched = 0, zeros = 0;
        List<String> missing = new ArrayList<>(), different = new ArrayList<>();
        for (DataValue v : sent) {
            String found = byPlace.getOrDefault(v.place(), List.of()).stream()
                    .filter(s -> same(v.categoryOptionCombo(), s.categoryOptionCombo(), defaultCombo) && same(v.attributeOptionCombo(), s.attributeOptionCombo(), defaultCombo))
                    .map(DataValue::value).findFirst().orElse(null);
            // DHIS2 doesn't store a 0 for data elements where zero isn't "significant"
            if (found == null && "0".equals(v.value())) zeros++;
            else if (found == null) missing.add(v.key() + " expected " + v.value());
            else if (new BigDecimal(found).compareTo(new BigDecimal(v.value())) != 0) different.add(v.key() + " expected " + v.value() + " found " + found);
            else matched++;
        }
        return new Comparison(sent.size(), matched, zeros, missing, different);
    }

    /** DHIS2 fills in its default for an option combo that wasn't sent. If that default is unknown, any will do. */
    private static boolean same(String sent, String stored, String defaultCombo) {
        String expected = sent == null ? defaultCombo : sent;
        return expected == null || expected.equals(stored);
    }
}
