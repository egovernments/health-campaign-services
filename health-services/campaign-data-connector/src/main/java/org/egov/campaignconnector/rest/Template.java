package org.egov.campaignconnector.rest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fills {placeholders} in a JSON shape written in YAML. */
final class Template {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([\\w.-]+)}");

    private Template() {}

    /** A text that is only a placeholder becomes the value itself, so a number stays a number. */
    static Object fill(Object shape, Function<String, Object> values) {
        return switch (shape) {
            case Map<?, ?> map -> {
                Map<String, Object> out = new LinkedHashMap<>();
                map.forEach((key, value) -> out.put(key.toString(), fill(value, values)));
                yield out;
            }
            case List<?> list -> {
                List<Object> out = new ArrayList<>();
                list.forEach(value -> out.add(fill(value, values)));
                yield out;
            }
            case String text -> {
                Matcher whole = PLACEHOLDER.matcher(text);
                yield whole.matches() ? values.apply(whole.group(1))
                        : PLACEHOLDER.matcher(text).replaceAll(m -> Matcher.quoteReplacement(String.valueOf(values.apply(m.group(1)))));
            }
            case null, default -> shape;
        };
    }

    static TreeSet<String> names(Object shape) {
        TreeSet<String> names = new TreeSet<>();
        texts(shape, text -> PLACEHOLDER.matcher(text).results().forEach(m -> names.add(m.group(1))));
        return names;
    }

    private static void texts(Object shape, Consumer<String> found) {
        switch (shape) {
            case Map<?, ?> map -> map.values().forEach(v -> texts(v, found));
            case List<?> list -> list.forEach(v -> texts(v, found));
            case String text -> found.accept(text);
            case null, default -> { }
        }
    }
}
