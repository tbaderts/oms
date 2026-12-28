package org.omslab.archfixtures;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.Order;

/** SPEC-0109 fixture: sets Order cancel state through the builder outside a pipeline task (P-10). */
public class P10CancelStateFixture {

    public Order cancel(Order order) {
        return order.toBuilder().cancelState(CancelState.CXL).build();
    }
}
