package org.example.oms.service.limits;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.oms.model.AccountLimit;
import org.example.oms.repository.AccountLimitRepository;
import org.example.oms.repository.OrderRepository;
import org.springframework.stereotype.Service;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The arithmetic and the locking behind the pre-trade limit rules of order creation (SPEC-0103), which
 * are declared in {@code OrderRules}. Runs inside the create transaction.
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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PreTradeLimitService {

    private final AccountLimitRepository accountLimitRepository;
    private final OrderRepository orderRepository;
    private final ReferencePriceSource referencePriceSource;
    private final PreTradeLimitMetrics metrics;
    private final EntityManager entityManager;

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
            case MARKET, MARKET_ON_CLOSE -> referencePriceSource.lastPrice(order.getSymbol());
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
        Optional<AccountLimit> limit = accountLimitRepository.findLockedByAccount(account);
        limit.ifPresent(entityManager::refresh);
        BigDecimal open = orderRepository.sumOpenExposure(account);
        return new Exposure(limit, open == null ? BigDecimal.ZERO : open);
    }

    /**
     * Records a refusal by a limit rule: counts it by limit type and logs it at INFO with the values that
     * decided it. Returns the refusal message.
     */
    public String refused(String ruleId, String limitType, Order order, Object limitValue, Object attempted, String message) {
        metrics.refused(limitType);
        log.info("Pre-trade limit refusal: account={}, clOrdId={}, rule={}, limit={}, attempted={}",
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
}
