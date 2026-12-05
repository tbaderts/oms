package org.example.oms.service.command;

import java.util.List;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.Execution;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCorrectCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.ExecutionWhackCmd;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCancelCmd;
import org.example.common.model.cmd.OrderCancelRejectCmd;
import org.example.common.model.cmd.OrderCancelRequestCmd;
import org.example.common.model.cmd.OrderCloseCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.OrderRejectCmd;
import org.example.common.model.cmd.OrderReplaceCmd;
import org.example.common.model.cmd.OrderReplaceRequestCmd;

/** One command of each of the 15 registered types, for the SPEC-0106 tests. */
final class CommandSamples {

    private CommandSamples() {}

    /** The order id each sample names: {@code ORD-<type>}; the create names none. */
    static String orderIdOf(Command command) {
        return command instanceof OrderCreateCmd ? null : "ORD-" + command.getClass().getSimpleName();
    }

    static List<Command> all() {
        return List.of(
                new OrderCreateCmd().type("OrderCreateCmd").commandId("C-OrderCreateCmd"),
                withOrder(new OrderAcceptCmd()),
                new ExecutionCreateCmd().type("ExecutionCreateCmd").commandId("C-ExecutionCreateCmd")
                        .execution(new Execution().execId("EX-1").orderId("ORD-ExecutionCreateCmd")),
                withOrder(new OrderRejectCmd()),
                withOrder(new OrderCancelCmd()),
                withOrder(new OrderCancelRequestCmd()),
                withOrder(new OrderCancelRejectCmd()),
                withOrder(new OrderExpireCmd()),
                withOrder(new OrderCloseCmd()),
                withOrder(new OrderPlaceCmd()),
                withOrder(new OrderReplaceRequestCmd()),
                withOrder(new OrderReplaceCmd()),
                withOrder(new ExecutionBustCmd()),
                withOrder(new ExecutionWhackCmd()),
                withOrder(new ExecutionCorrectCmd()));
    }

    private static Command withOrder(Command command) {
        String name = command.getClass().getSimpleName();
        command.setType(name);
        command.setCommandId("C-" + name);
        try {
            command.getClass().getMethod("setOrderId", String.class).invoke(command, "ORD-" + name);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name + " has no orderId", e);
        }
        return command;
    }
}
