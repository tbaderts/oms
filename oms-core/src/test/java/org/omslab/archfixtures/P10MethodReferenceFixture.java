package org.omslab.archfixtures;

import java.util.function.Consumer;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;

/** SPEC-0109 fixture: sets Order state through a method reference outside a pipeline task (P-10). */
public class P10MethodReferenceFixture {

    public Consumer<State> stateWriter(Order order) {
        return order::setState;
    }
}
