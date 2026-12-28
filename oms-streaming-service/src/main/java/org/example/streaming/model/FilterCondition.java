package org.example.streaming.model;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A single filter condition for stream filtering.
 * 
 * <p>Supports various comparison operators matching the OMS Query API format:
 * <ul>
 *   <li>EQ - equals (default for enum fields)</li>
 *   <li>LIKE - substring match (case-insensitive)</li>
 *   <li>GT, GTE, LT, LTE - numeric/date comparisons</li>
 *   <li>BETWEEN - inclusive range (value format: "min,max")</li>
 *   <li>IN - one of the values of an enum field (value format: "a,b,c")</li>
 * </ul>
 * 
 * <p>Query API parameter mapping:
 * <ul>
 *   <li>field=value → EQ</li>
 *   <li>field__like=value → LIKE</li>
 *   <li>field__gt=value → GT</li>
 *   <li>field__gte=value → GTE</li>
 *   <li>field__lt=value → LT</li>
 *   <li>field__lte=value → LTE</li>
 *   <li>field__between=a,b → BETWEEN</li>
 *   <li>field__in=a,b,c → IN</li>
 * </ul>
 * 
 * @see StreamFilter
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class FilterCondition {

    private String field;
    private Operator operator;
    private String value;
    
    /** For BETWEEN operator: second value */
    private String value2;
    
    /**
     * Supported filter operators matching OMS Query API.
     */
    public enum Operator {
        /** Equality comparison (default) */
        EQ,
        /** Substring match (case-insensitive) - maps to __like */
        LIKE,
        /** Greater than - maps to __gt */
        GT,
        /** Greater than or equal - maps to __gte */
        GTE,
        /** Less than - maps to __lt */
        LT,
        /** Less than or equal - maps to __lte */
        LTE,
        /** Inclusive range - maps to __between */
        BETWEEN,
        /** One of a comma-separated list, for enum fields (SPEC-0175) - maps to __in */
        IN
    }
    
    /**
     * Creates an equality filter condition.
     */
    public static FilterCondition eq(String field, String value) {
        return FilterCondition.builder()
                .field(field)
                .operator(Operator.EQ)
                .value(value)
                .build();
    }
    
    /**
     * Creates a LIKE (substring) filter condition.
     */
    public static FilterCondition like(String field, String value) {
        return FilterCondition.builder()
                .field(field)
                .operator(Operator.LIKE)
                .value(value)
                .build();
    }
    
    /**
     * Creates a BETWEEN filter condition.
     */
    public static FilterCondition between(String field, String min, String max) {
        return FilterCondition.builder()
                .field(field)
                .operator(Operator.BETWEEN)
                .value(min)
                .value2(max)
                .build();
    }
    
    /**
     * Converts to Query API parameter format.
     * @return parameter name (e.g., "price__between" or "symbol")
     */
    public String toQueryParam() {
        if (operator == null || operator == Operator.EQ) {
            return field;
        }
        return field + "__" + operator.name().toLowerCase(Locale.ROOT);
    }
    
    /**
     * Gets the value in Query API format. For BETWEEN, returns "value,value2", with nothing on the side
     * of a bound that is not set.
     */
    public String toQueryValue() {
        if (operator == Operator.BETWEEN) {
            String[] bounds = bounds();
            return bounds[0] + "," + bounds[1];
        }
        return value;
    }

    /**
     * The lower and upper bound of a BETWEEN, empty when not set. Both may also come as "a,b" in
     * {@code value}, as the Query API writes them.
     */
    public String[] bounds() {
        if (value2 == null && value != null) {
            String[] parts = value.split(",", -1);
            if (parts.length == 2) {
                return parts;
            }
        }
        return new String[] {value == null ? "" : value, value2 == null ? "" : value2};
    }
}
