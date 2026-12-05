package org.example.archfixtures;

import org.example.common.model.Order;
import org.example.common.model.State;

/** SPEC-0109 fixture: sets Order state through its setter outside a pipeline task (P-10). */
public class P10SetterFixture {

    public void fill(Order order) {
        order.setState(State.FILLED);
    }
}
