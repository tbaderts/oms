package org.example.common.util;

import tools.jackson.databind.json.JsonMapper;

/**
 * JSON for diagnostics and tests, with the same defaults as the application's Jackson 3 mapper
 * (SPEC-0109: ported from Jackson 2, closing TD-1).
 */
public final class JsonHelper {

    private static final JsonMapper MAPPER = JsonMapper.builder().findAndAddModules().build();

    private JsonHelper() {
        // Prevent instantiation
    }

    /**
     * @throws tools.jackson.core.JacksonException (unchecked) if the value cannot be serialized
     */
    public static String toJson(Object object) {
        return MAPPER.writeValueAsString(object);
    }
}
