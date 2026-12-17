package org.example.oms.service.limits;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.Order;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.service.command.BeforeTransaction;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Fetches the reference price of an unpriced create (MARKET, MARKET_ON_CLOSE) before the command's
 * transaction begins, so no database connection is held while the price service answers (SPEC-0138,
 * review finding R-3). The answer, an unavailable one included, is bound to the thread for the
 * dispatch, and the pre-trade rule uses it with no second call. Other commands fetch nothing.
 *
 * <p>An exception from the price source is bound as {@code unavailable} (D8): the rule refuses the
 * create and it is logged REFUSED, as in an outage, rather than failing before its transaction.
 */
@Slf4j
@Component
public class ReferencePricePrefetch implements BeforeTransaction {

    private final ReferencePriceSource referencePriceSource;

    public ReferencePricePrefetch(ReferencePriceSource referencePriceSource) {
        this.referencePriceSource = referencePriceSource;
    }

    @Override
    public Scope prepare(Command command) {
        if (!(command instanceof OrderCreateCmd create)) {
            return NONE.prepare(command);
        }
        Order order = create.getOrder();
        if (order == null || order.getSymbol() == null
                || (order.getOrdType() != OrdType.MARKET && order.getOrdType() != OrdType.MARKET_ON_CLOSE)) {
            return NONE.prepare(command);
        }
        ReferencePrice price;
        try {
            price = referencePriceSource.lastPrice(order.getSymbol());
        } catch (RuntimeException e) {
            log.warn("Reference price for {} failed; taken as unavailable", order.getSymbol(), e);
            price = ReferencePrice.unavailable();
        }
        return PrefetchedReferencePrice.bind(order.getSymbol(), price);
    }
}
