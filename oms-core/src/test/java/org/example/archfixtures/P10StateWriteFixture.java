package org.example.archfixtures;

import org.example.common.model.Order;
import org.example.common.model.State;

/** SPEC-0109 fixture: sets Order state outside a pipeline task (P-10). */
public class P10StateWriteFixture {

    public Order fill(Order order) {
        return order.toBuilder().state(State.FILLED).build();
    }
}
