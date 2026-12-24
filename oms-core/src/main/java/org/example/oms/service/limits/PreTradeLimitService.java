package org.example.oms.service.limits;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.oms.model.AccountLimit;
import org.example.oms.repository.AccountLimitRepository;
import org.example.oms.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import jakarta.persistence.EntityManager;

import lombok.extern.slf4j.Slf4j;

/**
 * The arithmetic and the locking behind the pre-trade limit rules of order creation (SPEC-0103), which
 * are declared in {@code OrderRules}. Runs inside the create transaction; the reference price of an
 * unpriced order was fetched before it began ({@link ReferencePricePrefetch}, SPEC-0138).
 *
 * <ul>
 *   <li><b>Check price:</b> {@code price} for LIMIT and STOP_LIMIT, {@code stopPx} for STOP, the price
 *       service's last for the unpriced types (MARKET, MARKET_ON_CLOSE). Only those call the price
 *       service.</li>
 *   <li><b>Notional:</b> {@code orderQty × check price}, exact (no rounding).</li>
 *   <li><b>Open exposure:</b> the gross notional of the account's open orders' {@code leavesQty}
 *       ({@link OrderRepository#sumOpenExposure}), read under the account's limit row lock, so creates for
 *       one account are serialised from this read to commit and cannot spend the same exposure twice.</li>
 * </ul>
 *
 * <p>The lock read and the exposure sum are each an observation (SPEC-0116), so a trace shows the spans
 * {@value #ACCOUNT_LOCK_SPAN} (the wait for the lock plus the read) and {@value #OPEN_EXPOSURE_SPAN} under
 * {@code task ValidateOrderTask}, and Micrometer times them as {@value #ACCOUNT_LOCK_OBSERVATION} and
 * {@value #OPEN_EXPOSURE_OBSERVATION}.
 */
@Slf4j
@Service
public class PreTradeLimitService {

    /** Observation and timer of the account limit row lock and its re-read (SPEC-0116). */
    public static final String ACCOUNT_LOCK_OBSERVATION = "oms.limits.account-lock";
    public static final String ACCOUNT_LOCK_SPAN = "limits account-lock";
    /** Observation and timer of the open-exposure sum (SPEC-0116). */
    public static final String OPEN_EXPOSURE_OBSERVATION = "oms.limits.open-exposure";
    public static final String OPEN_EXPOSURE_SPAN = "limits open-exposure";


    private final AccountLimitRepository accountLimitRepository;
    private final OrderRepository orderRepository;
    private final ReferencePriceSource referencePriceSource;
    private final PreTradeLimitMetrics metrics;
    private final EntityManager entityManager;
    private final ObservationRegistry observationRegistry;

    /** Without observations, for tests and callers outside Spring. */
    public PreTradeLimitService(AccountLimitRepository accountLimitRepository, OrderRepository orderRepository,
            ReferencePriceSource referencePriceSource, PreTradeLimitMetrics metrics, EntityManager entityManager) {
        this(accountLimitRepository, orderRepository, referencePriceSource, metrics, entityManager, ObservationRegistry.NOOP);
    }

    @Autowired
    public PreTradeLimitService(AccountLimitRepository accountLimitRepository, OrderRepository orderRepository,
            ReferencePriceSource referencePriceSource, PreTradeLimitMetrics metrics, EntityManager entityManager,
            ObservationRegistry observationRegistry) {
        this.accountLimitRepository = accountLimitRepository;
        this.orderRepository = orderRepository;
        this.referencePriceSource = referencePriceSource;
        this.metrics = metrics;
        this.entityManager = entityManager;
        this.observationRegistry = observationRegistry;
    }

    /** The account's open exposure, with its limits as read under the lock. */
    public record Exposure(Optional<AccountLimit> limit, BigDecimal open) {
    }

    /** The account's limits, without a lock; empty when it has none. */
    public Optional<AccountLimit> limitsFor(String account) {
        return accountLimitRepository.findById(account);
    }

    /** The price the order is valued at; asks the price service only for an order without a price of its own. */
    public ReferencePrice checkPrice(Order order) {
        return switch (order.getOrdType()) {
            case LIMIT, STOP_LIMIT -> priced(order.getPrice());
            case STOP -> priced(order.getStopPx());
            // Fetched before the transaction began (SPEC-0138); asked here only when it was not.
            case MARKET, MARKET_ON_CLOSE -> PrefetchedReferencePrice.of(order.getSymbol())
                    .orElseGet(() -> referencePriceSource.lastPrice(order.getSymbol()));
        };
    }

    /** Whether the order type has no price of its own and is valued by the price service. */
    public static boolean valuedByPriceService(Order order) {
        return order.getOrdType() == OrdType.MARKET
                || order.getOrdType() == OrdType.MARKET_ON_CLOSE;
    }

    /** {@code orderQty × checkPrice}, exact. */
    public BigDecimal notional(Order order, BigDecimal checkPrice) {
        return order.getOrderQty().multiply(checkPrice);
    }

    /**
     * Locks the account's limit row ({@code SELECT … FOR UPDATE}, held to the end of the transaction),
     * then sums its open exposure. The lock comes first: a concurrent create of the account waits for this
     * transaction and then sees its order. The limit is then re-read: {@link #limitsFor} already loaded it,
     * unlocked, into the persistence context, which the locking query would otherwise return unchanged, so
     * a limit changed meanwhile would be missed.
     */
    public Exposure openExposure(String account) {
        Optional<AccountLimit> limit = observation(ACCOUNT_LOCK_OBSERVATION, ACCOUNT_LOCK_SPAN).observe(() -> {
            Optional<AccountLimit> locked = accountLimitRepository.findLockedByAccount(account);
            locked.ifPresent(entityManager::refresh);
            return locked;
        });
        BigDecimal open = observation(OPEN_EXPOSURE_OBSERVATION, OPEN_EXPOSURE_SPAN)
                .observe(() -> orderRepository.sumOpenExposure(account));
        return new Exposure(limit, open == null ? BigDecimal.ZERO : open);
    }

    /**
     * Records a refusal by a limit rule: counts it by limit type and logs the values that decided it at
     * DEBUG; the dispatcher logs the refusal (SPEC-0141). Returns the refusal message.
     */
    public String refused(String ruleId, String limitType, Order order, Object limitValue, Object attempted, String message) {
        metrics.refused(limitType);
        log.debug("Pre-trade limit refusal: account={}, clOrdId={}, rule={}, limit={}, attempted={}",
                order.getAccount(), order.getClOrdId(), ruleId, plain(limitValue), plain(attempted));
        return message;
    }

    /** A number as a plain string without trailing zeros (1000.00000000 → 1000); other values as text. */
    public static String plain(Object value) {
        if (value instanceof BigDecimal number) {
            return number.signum() == 0 ? "0" : number.stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }

    private static ReferencePrice priced(BigDecimal price) {
        return price != null && price.signum() > 0 ? ReferencePrice.quoted(price) : ReferencePrice.noQuote();
    }

    private Observation observation(String name, String spanName) {
        return Observation.createNotStarted(name, observationRegistry).contextualName(spanName);
    }
}
