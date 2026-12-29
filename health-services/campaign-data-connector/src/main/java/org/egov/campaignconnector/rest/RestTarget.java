package org.egov.campaignconnector.rest;

import org.egov.campaignconnector.config.ConfigException;
import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.config.Profile.Code;
import org.egov.campaignconnector.destination.Comparison;
import org.egov.campaignconnector.destination.PlacedValue;
import org.egov.campaignconnector.destination.SendResult;
import org.egov.campaignconnector.destination.TargetHttp;
import org.egov.campaignconnector.destination.TargetSystem;
import org.egov.campaignconnector.destination.TargetValue;
import org.egov.campaignconnector.pipeline.Periods;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Sends JSON in the format described by {@link RestOptions}. */
final class RestTarget implements TargetSystem {

    static final String VALUE = "value", TENANT = "tenant", BOUNDARY = "boundary", INDICATOR = "indicator";

    private static final String OUR_INDICATOR = "ourIndicator";
    private static final Set<String> NAMES = Set.of(VALUE, TENANT, "campaign", BOUNDARY, INDICATOR, "ourBoundary", OUR_INDICATOR,
            "bucket", "period", "periodStart", "periodEnd");
    private static final JsonMapper JSON = new JsonMapper();

    private final Profile profile;
    private final RestOptions options;
    private final TargetHttp http;
    private final Object body;

    RestTarget(Profile profile, RestOptions options, TargetHttp http) {
        this.profile = profile;
        this.options = options;
        this.http = http;
        this.body = options.body() == null ? "{" + RestTargetFactory.ITEMS + "}" : options.body();
    }

    /** {boundary.x} and {indicator.x} are extra columns of the mapping files. */
    static boolean knows(String placeholder) {
        return NAMES.contains(placeholder) || placeholder.startsWith(BOUNDARY + ".") || placeholder.startsWith(INDICATOR + ".");
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> payload(PlacedValue v) {
        return (Map<String, Object>) Template.fill(options.item(), name -> value(name, v));
    }

    @Override
    public String place(PlacedValue v) {
        // two indicators with the same target code clash, even when our own name for them is in the item too
        return JSON.writeValueAsString(Template.fill(options.item(), name -> name.equals(VALUE) ? ""
                : name.equals(OUR_INDICATOR) ? v.indicator().code() : value(name, v)));
    }

    private Object value(String name, PlacedValue v) {
        return switch (name) {
            case VALUE -> new BigDecimal(v.value());
            case TENANT -> profile.tenantId();
            case "campaign" -> v.campaign().number();
            case BOUNDARY -> v.boundary().code();
            case INDICATOR -> v.indicator().code();
            case "ourBoundary" -> v.row().boundary();
            case OUR_INDICATOR -> v.row().indicator();
            case "bucket" -> v.row().bucket();
            case "period" -> v.period();
            case "periodStart" -> Periods.days(v.period(), profile.time().periodType()).start().toString();
            case "periodEnd" -> Periods.days(v.period(), profile.time().periodType()).end().toString();
            default -> name.startsWith(BOUNDARY + ".") ? column(v.boundary(), name) : column(v.indicator(), name);
        };
    }

    private static String column(Code code, String name) {
        String found = code.extra().get(name.substring(name.indexOf('.') + 1));
        if (found == null) throw new ConfigException("target.options: the mapping file has no value for {" + name + "} of " + code.code());
        return found;
    }

    @Override
    public SendResult testSend(List<TargetValue> values) {
        return options.testSend() == null ? SendResult.NOTHING : exchange(options.testSend(), values);
    }

    @Override
    public SendResult send(List<TargetValue> values) {
        return exchange(options.send(), values);
    }

    @Override
    public boolean canUndo() {
        return options.undo() != null;
    }

    @Override
    public SendResult undo(List<TargetValue> values) {
        return exchange(options.undo(), values);
    }

    @Override
    public Optional<Comparison> compare(List<TargetValue> sent) {
        return Optional.empty();
    }

    @Override
    public Map<String, String> check() {
        if (options.check() == null) return Map.of("answer", "not tried, target.options has no check");
        http.call(() -> http.client().method(HttpMethod.valueOf(options.check().method())).uri(options.check().path()).retrieve().toBodilessEntity());
        return Map.of("answer", "ok");
    }

    private SendResult exchange(RestOptions.Request request, List<TargetValue> values) {
        List<Map<String, Object>> items = values.stream().map(TargetValue::payload).toList();
        List<String> problems = new ArrayList<>();
        if (Template.names(body).contains(RestTargetFactory.ITEM)) {
            items.forEach(item -> problems.addAll(post(request, item)));
        } else {
            problems.addAll(post(request, items));
        }
        return new SendResult(problems, Map.of("values", values.size()));
    }

    private List<String> post(RestOptions.Request request, Object content) {
        Object filled = Template.fill(body, name -> name.equals(TENANT) ? profile.tenantId() : content);
        String answer = http.call(() -> http.client().method(HttpMethod.valueOf(request.method())).uri(request.path())
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).body(filled).retrieve().body(String.class));
        return problems(answer);
    }

    List<String> problems(String answer) {
        if (options.accepted() == null && options.problems() == null) return List.of();
        JsonNode json;
        try {
            json = JSON.readTree(answer == null || answer.isBlank() ? "{}" : answer);
        } catch (tools.jackson.core.JacksonException e) {
            return List.of("the answer is not JSON");
        }
        List<String> out = new ArrayList<>();
        if (options.problems() != null) {
            JsonNode found = at(json, options.problems());
            if (found.isArray()) found.forEach(p -> out.add(text(p)));
            // a system that counts its errors says 0 or false when there are none
            else if (found.isContainer() ? !found.isEmpty() : !Set.of("", "0", "false").contains(found.asString(""))) out.add(text(found));
        }
        if (out.isEmpty() && options.accepted() != null) {
            String found = at(json, options.accepted().field()).asString("nothing");
            if (!found.equals(options.accepted().equals())) out.add(options.accepted().field() + " is " + found + ", not " + options.accepted().equals());
        }
        return out;
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : node.toString();
    }

    private static JsonNode at(JsonNode json, String path) {
        return json.at("/" + path.replace('.', '/'));
    }
}
