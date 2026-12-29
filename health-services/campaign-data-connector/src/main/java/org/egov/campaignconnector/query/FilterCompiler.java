package org.egov.campaignconnector.query;

import org.egov.campaignconnector.config.ConfigException;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Turns a filter from the config into a SQL condition.
 * <pre>
 * name                          a fragment
 * [a, b]                        a AND b
 * { field: value }              equals
 * { field: [v1, v2] }           one of
 * { field: { gte: 3, lt: 9 } }  compare (eq ne gt gte lt lte in notIn)
 * { anyOf: [a, b] }             a OR b
 * { not: a }                    NOT a
 * </pre>
 * Several entries in one map are joined with AND.
 */
public final class FilterCompiler {

    private static final Map<String, String> COMPARE =
            Map.of("eq", "=", "ne", "!=", "gt", ">", "gte", ">=", "lt", "<", "lte", "<=");

    private final Map<String, String> fields;
    private final Map<String, Object> fragments;
    private final SqlParams params;
    private final Deque<String> open = new ArrayDeque<>();

    public FilterCompiler(Map<String, String> fields, Map<String, Object> fragments, SqlParams params) {
        this.fields = fields;
        this.fragments = fragments;
        this.params = params;
    }

    public String compile(Object filter) {
        return switch (filter) {
            case null -> "1";
            case String fragment -> fragment(fragment);
            case List<?> all -> join(all, " AND ");
            case Map<?, ?> map when map.isEmpty() -> "1";
            case Map<?, ?> map -> map.entrySet().stream().map(e -> entry(String.valueOf(e.getKey()), e.getValue()))
                    .collect(Collectors.joining(" AND ", "(", ")"));
            default -> throw new ConfigException("filter '" + filter + "' is not a fragment name, a list or a map");
        };
    }

    private String fragment(String name) {
        if (!fragments.containsKey(name)) throw new ConfigException("unknown fragment '" + name + "'");
        if (open.contains(name)) throw new ConfigException("fragment '" + name + "' refers to itself");
        open.push(name);
        try {
            return compile(fragments.get(name));
        } finally {
            open.pop();
        }
    }

    private String join(List<?> parts, String operator) {
        if (parts.isEmpty()) throw new ConfigException("a filter list is empty");
        return parts.stream().map(this::compile).collect(Collectors.joining(operator, "(", ")"));
    }

    private String entry(String key, Object value) {
        return switch (key) {
            case "anyOf" -> {
                if (!(value instanceof List<?> parts)) throw new ConfigException("anyOf needs a list");
                yield join(parts, " OR ");
            }
            case "not" -> "NOT (" + compile(value) + ")";
            default -> condition(column(fields, key), key, value);
        };
    }

    private String condition(String column, String field, Object value) {
        return switch (value) {
            case null -> throw new ConfigException("field '" + field + "' has no value to compare with");
            case List<?> any -> in(column, any);
            case Map<?, ?> tests when !tests.isEmpty() -> tests.entrySet().stream()
                    .map(t -> compare(column, String.valueOf(t.getKey()), t.getValue())).collect(Collectors.joining(" AND "));
            case Map<?, ?> none -> throw new ConfigException("field '" + field + "' has no value to compare with");
            default -> column + " = " + params.add(value);
        };
    }

    private String compare(String column, String operator, Object value) {
        return switch (operator) {
            case "in" -> in(column, value);
            case "notIn" -> "NOT (" + in(column, value) + ")";
            default -> {
                String sql = COMPARE.get(operator);
                if (sql == null) throw new ConfigException("unknown comparison '" + operator + "'");
                yield column + " " + sql + " " + params.add(value);
            }
        };
    }

    private String in(String column, Object values) {
        if (!(values instanceof Collection<?> list) || list.isEmpty()) throw new ConfigException("a value list is empty");
        return column + " IN (" + list.stream().map(params::add).collect(Collectors.joining(", ")) + ")";
    }

    /** Column behind a logical field name. */
    public static String column(Map<String, String> fields, String field) {
        if (!fields.containsKey(field)) throw new ConfigException("unknown field '" + field + "'");
        return SqlParams.name(fields.get(field));
    }
}
