package org.omslab.core.service.command;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.ExecutionBustCmd;
import org.omslab.common.model.cmd.ExecutionCorrectCmd;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.ExecutionWhackCmd;
import org.omslab.common.model.cmd.OrdType;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCloseCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.OrderExpireCmd;
import org.omslab.common.model.cmd.OrderPlaceCmd;
import org.omslab.common.model.cmd.OrderRejectCmd;
import org.omslab.common.model.cmd.OrderReplaceCmd;
import org.omslab.common.model.cmd.OrderReplaceRequestCmd;
import org.omslab.common.model.cmd.TimeInForce;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.security.OmsRole;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.lifecycle.LifecycleAction;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Every command type oms-core handles, declared once (SPEC-0106): its command-API model, its Avro
 * record and mapping, the order it names, its processor and how the processor's result becomes a
 * {@link CommandDispatch}, the problem type of its REST refusal, the roles that may send it over
 * REST (SPEC-0098: an empty set means no caller may), and whether a refusal over Kafka is final or
 * kept (SPEC-0135: {@link RefusalPolicy#KEPT} for the six types the venue reports its facts with).
 *
 * <p>Adding a command type: add it to the contracts in oms-contracts, then one entry here.
 * {@code CommandRegistryCompletenessTest} fails until the entry exists.
 *
 * <p>The Avro records share their simple names with the command-API models, so they are written
 * fully qualified here: this is the one place both packages meet.
 */
@Configuration(proxyBeanMethods = false)
public class CommandRegistrations {

    static final URI PLACEMENT_REFUSED = URI.create("urn:oms:error:placement-refused");
    static final URI EXECUTION_REFUSED = URI.create("urn:oms:error:execution-refused");

    @Bean
    CommandRegistry commandRegistry(
            OrderCreateCommandProcessor create,
            ExecutionCommandProcessor fill,
            OrderPlaceCommandProcessor place,
            OrderLifecycleCommandProcessor lifecycle,
            ExecutionLifecycleCommandProcessor executionLifecycle,
            OrderMapper orderMapper) {
        return new CommandRegistry(types(create, fill, place, lifecycle, executionLifecycle, orderMapper));
    }

    /**
     * Every command type oms-core handles, once, in the order of the command API's discriminator
     * mapping. Public so that tests can build a real registry over mocked processors.
     */
    public static List<CommandType<?, ?>> types(
            OrderCreateCommandProcessor create,
            ExecutionCommandProcessor fill,
            OrderPlaceCommandProcessor place,
            OrderLifecycleCommandProcessor lifecycle,
            ExecutionLifecycleCommandProcessor executionLifecycle,
            OrderMapper orderMapper) {
        // Mapped explicitly: Jackson's convertValue fails on Avro records (getSchema()).
        return List.of(
                CommandType.of(OrderCreateCmd.class, org.omslab.common.model.msg.OrderCreateCmd.class)
                        .fromAvro(m -> new OrderCreateCmd().order(orderMapper.toCmdOrder(m.getOrder())))
                        // A create names no order yet.
                        .orderId(c -> null)
                        .handler((c, origin) -> created(create, c, origin))
                        .roles(OmsRole.CLIENT)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class)
                        .fromAvro(m -> new OrderAcceptCmd().orderId(m.getOrderId()))
                        .orderId(OrderAcceptCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                CommandType.of(ExecutionCreateCmd.class, org.omslab.common.model.msg.ExecutionCreateCmd.class)
                        .fromAvro(m -> new ExecutionCreateCmd().execution(orderMapper.toCmdExecution(m.getExecution())))
                        .orderId(CommandRegistrations::fillOrderId)
                        .handler((c, origin) -> filled(fill, orderMapper, c))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                CommandType.of(OrderRejectCmd.class, org.omslab.common.model.msg.OrderRejectCmd.class)
                        .fromAvro(m -> new OrderRejectCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderRejectCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                CommandType.of(OrderCancelCmd.class, org.omslab.common.model.msg.OrderCancelCmd.class)
                        .fromAvro(m -> new OrderCancelCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderCancelCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                CommandType.of(OrderCancelRequestCmd.class, org.omslab.common.model.msg.OrderCancelRequestCmd.class)
                        .fromAvro(m -> new OrderCancelRequestCmd().orderId(m.getOrderId()))
                        .orderId(OrderCancelRequestCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.CLIENT)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderCancelRejectCmd.class, org.omslab.common.model.msg.OrderCancelRejectCmd.class)
                        .fromAvro(m -> new OrderCancelRejectCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderCancelRejectCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                CommandType.of(OrderExpireCmd.class, org.omslab.common.model.msg.OrderExpireCmd.class)
                        .fromAvro(m -> new OrderExpireCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderExpireCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.OPS)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderCloseCmd.class, org.omslab.common.model.msg.OrderCloseCmd.class)
                        .fromAvro(m -> new OrderCloseCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderCloseCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.OPS)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderPlaceCmd.class, org.omslab.common.model.msg.OrderPlaceCmd.class)
                        .fromAvro(m -> new OrderPlaceCmd()
                                .orderId(m.getOrderId())
                                .orderQty(m.getOrderQty())
                                .ordType(m.getOrdType() != null ? OrdType.valueOf(m.getOrdType().name()) : null)
                                .price(m.getPrice())
                                .timeInForce(m.getTimeInForce() != null ? TimeInForce.valueOf(m.getTimeInForce().name()) : null)
                                .exDestination(m.getExDestination()))
                        .orderId(OrderPlaceCmd::getOrderId)
                        .handler((c, origin) -> placed(place, c, origin))
                        // A placement's refusal is a problem detail (SPEC-0022, design D14).
                        .refusalProblemType(PLACEMENT_REFUSED)
                        .roles(OmsRole.TRADER)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderReplaceRequestCmd.class, org.omslab.common.model.msg.OrderReplaceRequestCmd.class)
                        .fromAvro(m -> new OrderReplaceRequestCmd()
                                .orderId(m.getOrderId())
                                .orderQty(m.getOrderQty())
                                .price(m.getPrice()))
                        .orderId(OrderReplaceRequestCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.CLIENT)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(OrderReplaceCmd.class, org.omslab.common.model.msg.OrderReplaceCmd.class)
                        .fromAvro(m -> new OrderReplaceCmd().orderId(m.getOrderId()).text(m.getText()))
                        .orderId(OrderReplaceCmd::getOrderId)
                        .handler((c, origin) -> lifecycle(lifecycle, c, origin))
                        .roles(OmsRole.VENUE)
                        .refusal(RefusalPolicy.KEPT)
                        .build(),
                // A bust, whack or correction of one execution (SPEC-0030); refused as a problem detail (D9).
                CommandType.of(ExecutionBustCmd.class, org.omslab.common.model.msg.ExecutionBustCmd.class)
                        .fromAvro(m -> new ExecutionBustCmd().orderId(m.getOrderId()).executionId(m.getExecutionId()))
                        .orderId(ExecutionBustCmd::getOrderId)
                        .handler((c, origin) -> executionLifecycle(executionLifecycle, c, origin))
                        .refusalProblemType(EXECUTION_REFUSED)
                        .roles(OmsRole.OPS)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(ExecutionWhackCmd.class, org.omslab.common.model.msg.ExecutionWhackCmd.class)
                        .fromAvro(m -> new ExecutionWhackCmd().orderId(m.getOrderId()).executionId(m.getExecutionId()))
                        .orderId(ExecutionWhackCmd::getOrderId)
                        .handler((c, origin) -> executionLifecycle(executionLifecycle, c, origin))
                        .refusalProblemType(EXECUTION_REFUSED)
                        .roles(OmsRole.OPS)
                        .refusal(RefusalPolicy.FINAL)
                        .build(),
                CommandType.of(ExecutionCorrectCmd.class, org.omslab.common.model.msg.ExecutionCorrectCmd.class)
                        .fromAvro(m -> new ExecutionCorrectCmd()
                                .orderId(m.getOrderId())
                                .execRefId(m.getExecRefId())
                                .execId(m.getExecId())
                                .lastQty(m.getLastQty())
                                .lastPx(m.getLastPx())
                                .transactTime(m.getTransactTime() != null
                                        ? OffsetDateTime.ofInstant(m.getTransactTime(), ZoneOffset.UTC)
                                        : null))
                        .orderId(ExecutionCorrectCmd::getOrderId)
                        .handler((c, origin) -> executionLifecycle(executionLifecycle, c, origin))
                        .refusalProblemType(EXECUTION_REFUSED)
                        .roles(OmsRole.OPS)
                        .refusal(RefusalPolicy.FINAL)
                        .build());
    }

    private static String fillOrderId(ExecutionCreateCmd fill) {
        return fill.getExecution() != null ? fill.getExecution().getOrderId() : null;
    }

    private static CommandDispatch created(OrderCreateCommandProcessor processor, OrderCreateCmd command, CommandOrigin origin) {
        ProcessorResult result = processor.process(command, origin.receivedAt());
        if (result.isSuccess()) {
            return new CommandDispatch.Applied(
                    result.getOrderId(), result.getResultId(), result.getOrderVersion(),
                    "Order created successfully: " + result.getOrderId(), true, CommandFacts.of(command, result));
        }
        // A refused create never got an order: the id assigned in the pipeline was rolled back.
        return refused(command, null, result.getErrorMessage(), result.isDuplicate(),
                "Order creation failed: " + result.getErrorMessage());
    }

    private static CommandDispatch filled(ExecutionCommandProcessor processor, OrderMapper orderMapper, ExecutionCreateCmd fill) {
        var execution = orderMapper.toExecution(fill.getExecution());
        ProcessorResult result = processor.process(execution, fill);
        if (result.isSuccess()) {
            return new CommandDispatch.Applied(
                    result.getOrderId(), result.getResultId(), result.getOrderVersion(),
                    "Execution processed successfully", true, CommandFacts.of(fill, result));
        }
        // The processor falls back to "Execution processing failed" when no task gave a reason.
        String reason = result.getErrorMessage() != null ? result.getErrorMessage() : "Execution processing failed";
        // The reason in the answer too: a client refused on its expected version (SPEC-0050), or on
        // anything else, learns why.
        String message = reason.startsWith("Execution processing failed") ? reason : "Execution processing failed: " + reason;
        // A stored execId is a repeat, which the Kafka listener acknowledges (SPEC-0135).
        return new CommandDispatch.Refused(
                result.getOrderId(), reason, result.isDuplicate(), OrderEventAppender.commandIdOf(fill), message,
                false, result.isAlreadyApplied(), result.getConflict());
    }

    private static CommandDispatch placed(OrderPlaceCommandProcessor processor, OrderPlaceCmd command, CommandOrigin origin) {
        ProcessorResult result = processor.process(command, origin.receivedAt());
        if (result.isSuccess()) {
            // Logged under the client order the command addresses, with its PLACE version; the API
            // reports the new market order's id (SPEC-0022).
            return new CommandDispatch.Applied(
                    result.getOrderId(), result.getResultId(), result.getOrderVersion(),
                    "Market order " + result.getResultId() + " placed for client order " + result.getOrderId(),
                    true, CommandFacts.of(command, result));
        }
        return new CommandDispatch.Refused(
                result.getOrderId(), result.getErrorMessage(), result.isDuplicate(),
                OrderEventAppender.commandIdOf(command), "Placement refused: " + result.getErrorMessage(),
                result.isNotFound()).because(result.getConflict());
    }

    private static CommandDispatch executionLifecycle(
            ExecutionLifecycleCommandProcessor processor, Command command, CommandOrigin origin) {
        ProcessorResult result = processor.process(command, origin.receivedAt());
        if (result.isSuccess()) {
            return new CommandDispatch.Applied(
                    result.getOrderId(), result.getResultId(), result.getOrderVersion(),
                    result.getAction() + " applied to order " + result.getOrderId() + ", execution " + result.getResultId(),
                    false, CommandFacts.of(command, result));
        }
        return refused(command, result.getOrderId(), result.getErrorMessage(), result.isDuplicate(), result.getErrorMessage())
                .because(result.getConflict());
    }

    private static CommandDispatch lifecycle(OrderLifecycleCommandProcessor processor, Command command, CommandOrigin origin) {
        ProcessorResult result = processor.process(command, origin.receivedAt());
        boolean accept = result.getAction() == LifecycleAction.ACCEPT;
        if (result.isSuccess()) {
            return new CommandDispatch.Applied(
                    result.getOrderId(), result.getResultId(), result.getOrderVersion(),
                    accept
                            ? "Order accepted successfully: " + result.getOrderId()
                            : result.getAction() + " applied to order " + result.getOrderId(),
                    false, CommandFacts.of(command, result));
        }
        return refused(command, result.getOrderId(), result.getErrorMessage(), result.isDuplicate(),
                accept ? "Order acceptance failed: " + result.getErrorMessage() : result.getErrorMessage())
                .because(result.getConflict());
    }

    private static CommandDispatch.Refused refused(
            Command command, String orderId, String reason, boolean duplicate, String message) {
        return new CommandDispatch.Refused(orderId, reason, duplicate, OrderEventAppender.commandIdOf(command), message);
    }
}
