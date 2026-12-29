package org.egov.campaignconnector.rest;

import org.egov.campaignconnector.config.Profile;
import org.egov.campaignconnector.destination.TargetFactory;
import org.egov.campaignconnector.destination.TargetHttpFactory;
import org.egov.campaignconnector.destination.TargetSystem;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Any system that takes JSON over HTTP. Its format is in {@code target.options}, so it needs no code. */
@Component
public class RestTargetFactory implements TargetFactory {

    static final String TYPE = "REST", ITEM = "item", ITEMS = "items";

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private final TargetHttpFactory http;

    public RestTargetFactory(TargetHttpFactory http) {
        this.http = http;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public List<String> mistakes(Map<String, Object> options, Set<String> boundaryColumns, Set<String> indicatorColumns) {
        RestOptions o;
        try {
            o = JSON.convertValue(options, RestOptions.class);
        } catch (JacksonException e) {
            return List.of(e.getOriginalMessage());
        }
        List<String> out = new ArrayList<>();
        if (o.send() == null) out.add("send is missing");
        if (o.item() == null || o.item().isEmpty()) out.add("item is missing");
        Stream.of(o.send(), o.testSend(), o.undo(), o.check()).filter(r -> r != null && (r.path() == null || r.method() == null || !METHODS.contains(r.method())))
                .forEach(r -> out.add("send, testSend, undo and check need path and method, one of " + new TreeSet<>(METHODS)));
        if (o.accepted() != null && (o.accepted().field() == null || o.accepted().equals() == null)) out.add("accepted needs field and equals");
        Template.names(o.item()).stream().filter(n -> !RestTarget.knows(n)).forEach(n -> out.add("item: unknown placeholder {" + n + "}"));
        missing(o, RestTarget.BOUNDARY, boundaryColumns, out);
        missing(o, RestTarget.INDICATOR, indicatorColumns, out);
        if (o.item() != null && !Template.names(o.item()).contains(RestTarget.VALUE)) out.add("item has no {value}");
        if (o.body() != null) {
            Set<String> inBody = Template.names(o.body());
            if (inBody.contains(ITEM) == inBody.contains(ITEMS)) out.add("body needs either {items} or {item}");
            inBody.stream().filter(n -> !Set.of(ITEM, ITEMS, RestTarget.TENANT).contains(n)).forEach(n -> out.add("body: unknown placeholder {" + n + "}"));
        }
        return out;
    }

    private static void missing(RestOptions o, String file, Set<String> columns, List<String> out) {
        Template.names(o.item()).stream().filter(n -> n.startsWith(file + ".") && !columns.contains(n.substring(file.length() + 1)))
                .forEach(n -> out.add("item: {" + n + "} has no column in " + file + "-mapping.csv"));
    }

    @Override
    public TargetSystem open(Profile profile) {
        RestOptions o = JSON.convertValue(profile.target().options(), RestOptions.class);
        return new RestTarget(profile, o, http.open(profile.target().baseUrl(), profile.target(),
                o.tokenHeader() == null ? HttpHeaders.AUTHORIZATION : o.tokenHeader(), o.tokenPrefix() == null ? "Bearer " : o.tokenPrefix(),
                o.headers() == null ? Map.of() : o.headers()));
    }
}
