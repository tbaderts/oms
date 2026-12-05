package org.example.oms.service.limits;

/** Where the reference price of a MARKET order comes from (SPEC-0103): the price service. */
public interface ReferencePriceSource {

    /** The symbol's last price, or why there is none; never throws for an answer it cannot use. */
    ReferencePrice lastPrice(String symbol);
}
