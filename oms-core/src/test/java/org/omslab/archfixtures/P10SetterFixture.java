package org.omslab.archfixtures;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;

/** SPEC-0109 fixture: sets Order state through its setter outside a pipeline task (P-10). */
public class P10SetterFixture {

    public void fill(Order order) {
        order.setState(State.FILLED);
    }
}
