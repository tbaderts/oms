package org.example.streaming.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Filter criteria for Trade Blotter streams.
 * 
 * <p>Filter format matches the OMS Query API specification. Filters are represented
 * as a list of conditions that all apply. The search knows no OR, so a filter that asks for one over
 * several conditions is refused (SPEC-0170).
 * 
 * <p>Example JSON from UI:
 * <pre>
 * {
 *   "logicalOperator": "AND",
 *   "filters": [
 *     {"field": "symbol", "operator": "EQ", "value": "INTC"},
 *     {"field": "side", "operator": "EQ", "value": "BUY"},
 *     {"field": "price", "operator": "BETWEEN", "value": "30", "value2": "50"}
 *   ]
 * }
 * </pre>
 * 
 * <p>These filters are applied to:
 * <ol>
 *   <li>REST API query to fetch initial snapshot from OMS Core</li>
 *   <li>Real-time Kafka stream filtering</li>
 * </ol>
 * 
 * @see FilterCondition
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class StreamFilter {

    @Builder.Default
    private LogicalOperator logicalOperator = LogicalOperator.AND;
    
    @Builder.Default
    private List<FilterCondition> filters = new ArrayList<>();
    
    /** Whether to include initial snapshot from REST API */
    @Builder.Default
    private boolean includeSnapshot = true;

    /** The most snapshot rows a client keeps; no client may make the server page more (SPEC-0057). */
    public static final int MAX_SNAPSHOT_LIMIT = 100_000;

    /**
     * How many snapshot rows the client keeps, its {@code maxStreamingRows} (SPEC-0057). The server
     * sends at most that many, the newest. Null means unbounded, as before SPEC-0057.
     */
    private Integer snapshotLimit;

    public enum LogicalOperator {
        AND, OR
    }

    /**
     * The snapshot limit to apply: {@code Integer.MAX_VALUE} when none was sent, otherwise
     * {@link #snapshotLimit} kept within 0 and {@link #MAX_SNAPSHOT_LIMIT}.
     */
    public int effectiveSnapshotLimit() {
        if (snapshotLimit == null) {
            return Integer.MAX_VALUE;
        }
        return Math.clamp(snapshotLimit, 0, MAX_SNAPSHOT_LIMIT);
    }

    public boolean isEmpty() {
        return filters == null || filters.isEmpty();
    }
    
    /**
     * The conditions as Query API parameters, all of them (SPEC-0170): two conditions with the same field
     * and operator are two values of one parameter, and the search applies both.
     *
     * <p>Example: {symbol=[INTC], price__between=[30,50]}
     *
     * @return the values of each query parameter, in the order of the conditions
     */
    public Map<String, List<String>> toQueryParams() {
        Map<String, List<String>> params = new LinkedHashMap<>();
        if (!isEmpty()) {
            for (FilterCondition condition : filters) {
                params.computeIfAbsent(condition.toQueryParam(), name -> new ArrayList<>()).add(condition.toQueryValue());
            }
        }
        return params;
    }
    
    /**
     * Creates a simple equality filter.
     */
    public static StreamFilter eq(String field, String value) {
        return StreamFilter.builder()
                .filters(List.of(FilterCondition.eq(field, value)))
                .build();
    }
    
    /**
     * Creates a filter with multiple equality conditions (AND).
     */
    public static StreamFilter and(FilterCondition... conditions) {
        return StreamFilter.builder()
                .logicalOperator(LogicalOperator.AND)
                .filters(List.of(conditions))
                .build();
    }
    
    /**
     * Creates an empty filter that includes snapshot (no filtering).
     */
    public static StreamFilter withSnapshot() {
        return StreamFilter.builder()
                .includeSnapshot(true)
                .build();
    }
    
    /**
     * Creates an empty filter without snapshot (live stream only).
     */
    public static StreamFilter liveOnly() {
        return StreamFilter.builder()
                .includeSnapshot(false)
                .build();
    }
}
