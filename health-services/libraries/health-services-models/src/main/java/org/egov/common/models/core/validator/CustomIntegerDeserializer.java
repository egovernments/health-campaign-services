package org.egov.common.models.core.validator;

import tools.jackson.core.JsonParser;
import tools.jackson.core.io.NumberInput;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.deser.std.StdDeserializer;
import org.egov.tracer.model.CustomException;

// Custom deserializer for Integer values
public class CustomIntegerDeserializer extends StdDeserializer<Integer> {

    public CustomIntegerDeserializer() {
        this(Integer.class);
    }

    public CustomIntegerDeserializer(Class<?> vc) {
        super(vc);
    }

    @Override
    public Integer deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) {

        // Read the JSON tree from the parser
        JsonNode node = jsonParser.objectReadContext().readTree(jsonParser);
        // Preserve Jackson 2 string coercion and numeric narrowing.
        String value = node.isNull() ? "null" : node.asString("");
        Number numericValue = node.isNumber() ? node.numberValue() : null;
        long longValue = numericValue == null
                ? NumberInput.parseAsLong(value, 0L) : numericValue.longValue();
        if (longValue > Integer.MAX_VALUE) {
            throw new CustomException("INVALID_INPUT","Value must be an Integer");
        }

        // Parse the quantity as an integer
        int quantity = numericValue == null
                ? NumberInput.parseAsInt(value, 0) : numericValue.intValue();

        // Check if the parsed quantity matches the original string representation
        if ((double) quantity != Double.parseDouble(value)) {
            throw new CustomException("INVALID_INPUT", "Quantity must be an integer");
        }

        // Return the parsed quantity
        return quantity;
    }
}
