package org.example.common.state;

import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.springframework.stereotype.Component;

/**
 * Which state machine governs an order (SPEC-0029).
 *
 * <p>Every processor and task asks here instead of building its own. The configuration is the leg's
 * (SPEC-0022): a client order (leg CLI) runs the {@linkplain OrderStateMachineConfig#client() client
 * configuration}; a market order, and an order without a leg, the
 * {@linkplain OrderStateMachineConfig#product() product configuration}.
 */
@Component
public class OrderStateMachines {

    private final StateMachine<State> product = OrderStateMachineConfig.createProduct();
    private final StateMachine<State> client = OrderStateMachineConfig.createClient();

    public StateMachine<State> forOrder(Order order) {
        return order != null && order.getLeg() == Leg.CLI ? client : product;
    }
}
