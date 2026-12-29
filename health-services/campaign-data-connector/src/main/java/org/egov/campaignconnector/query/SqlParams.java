package org.egov.campaignconnector.query;

import org.egov.campaignconnector.config.ConfigException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Values of a query, sent beside the SQL and never inside it. Table and column names can't be sent that way, so they are checked. */
public final class SqlParams {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private final Map<String, String> values = new LinkedHashMap<>();

    /** Adds a value and returns the placeholder to put in the SQL. */
    public String add(Object value) {
        String type = switch (value) {
            case Boolean b -> "Bool";
            case Integer i -> "Int64";
            case Long l -> "Int64";
            case BigInteger i -> "Int64";
            case Double d -> "Float64";
            case Float f -> "Float64";
            case BigDecimal d -> "Float64";
            case String s -> "String";
            case null, default -> throw new ConfigException("'" + value + "' is not a text, number or true/false");
        };
        String name = "p" + values.size();
        values.put(name, value.toString());
        return "{" + name + ":" + type + "}";
    }

    public Map<String, String> values() {
        return values;
    }

    /** The table or column name itself, once it is known to be a plain name. */
    public static String name(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new ConfigException("'" + name + "' is not a plain table or column name");
        }
        return name;
    }
}
