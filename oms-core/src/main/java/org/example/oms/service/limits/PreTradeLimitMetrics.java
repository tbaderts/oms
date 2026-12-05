package org.example.oms.service.limits;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Orders refused by a pre-trade limit rule (SPEC-0103), by limit type: {@code oms.pretrade.limit.refusals}
 * ({@code oms_pretrade_limit_refusals_total} in Prometheus), tag {@code limit}. Every type is registered
 * at start, so each series exists at zero before its first refusal.
 */
@Component
public class PreTradeLimitMetrics {

    public static final String NO_LIMITS = "no_limits";
    public static final String CURRENCY = "currency";
    public static final String NO_REFERENCE_PRICE = "no_reference_price";
    public static final String ORDER_QTY = "order_qty";
    public static final String ORDER_NOTIONAL = "order_notional";
    public static final String OPEN_EXPOSURE = "open_exposure";

    /** The bounded set of {@code limit} tag values. */
    public static final List<String> LIMITS =
            List.of(NO_LIMITS, CURRENCY, NO_REFERENCE_PRICE, ORDER_QTY, ORDER_NOTIONAL, OPEN_EXPOSURE);

    private final Map<String, Counter> refusals;

    public PreTradeLimitMetrics(MeterRegistry registry) {
        this.refusals = LIMITS.stream().collect(Collectors.toUnmodifiableMap(Function.identity(),
                limit -> Counter.builder("oms.pretrade.limit.refusals")
                        .description("Orders refused at creation by a pre-trade limit, by limit type")
                        .tag("limit", limit)
                        .register(registry)));
    }

    /** Counts one refusal by this limit type, one of {@link #LIMITS}. */
    public void refused(String limit) {
        Counter counter = refusals.get(limit);
        if (counter == null) {
            throw new IllegalArgumentException("unknown limit type: " + limit);
        }
        counter.increment();
    }
}
