package tech.maola.invoicing.adapter.angola.client;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tech.maola.invoicing.spi.ComplianceException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON text posted to AGT. Numbers are {@link BigDecimal} so a stored body can be sent again unchanged. */
public final class AgtJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);

    private AgtJson() {
    }

    public static String write(Map<String, Object> body) {
        try {
            return MAPPER.writeValueAsString(body);
        } catch (Exception ex) {
            throw new ComplianceException("AGT_REQUEST", "Could not encode the AGT request");
        }
    }

    public static Map<String, Object> read(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                throw new ComplianceException("AGT_REQUEST", "Could not read the signed batch");
            }
            return freeze(value(node));
        } catch (ComplianceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ComplianceException("AGT_REQUEST", "Could not read the signed batch");
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> freeze(Object value) {
        return Collections.unmodifiableMap((Map<String, Object>) copy(value));
    }

    private static Object value(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(entry -> map.put(entry.getKey(), value(entry.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(child -> list.add(value(child)));
            return list;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        return node.asText();
    }

    private static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), copy(item)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(AgtJson::copy).toList();
        }
        return value;
    }
}
