package org.omslab.core.service.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.lifecycle.LifecycleAction;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** SPEC-0106: one registry entry per command type, routing each to its processor. */
@ExtendWith(MockitoExtension.class)
class CommandRegistryTest {

    private static final CommandOrigin REST = CommandOrigin.rest(null, Instant.parse("2026-12-05T10:00:00Z"));

    /** Which processor handles each type, as CommandDispatcher.route did before SPEC-0106. */
    private static final Map<String, String> PROCESSOR = Map.ofEntries(
            Map.entry("OrderCreateCmd", "create"),
            Map.entry("ExecutionCreateCmd", "fill"),
            Map.entry("OrderPlaceCmd", "place"),
            Map.entry("ExecutionBustCmd", "executionLifecycle"),
            Map.entry("ExecutionWhackCmd", "executionLifecycle"),
            Map.entry("ExecutionCorrectCmd", "executionLifecycle"),
            Map.entry("OrderAcceptCmd", "lifecycle"),
            Map.entry("OrderRejectCmd", "lifecycle"),
            Map.entry("OrderCancelCmd", "lifecycle"),
            Map.entry("OrderCancelRequestCmd", "lifecycle"),
            Map.entry("OrderCancelRejectCmd", "lifecycle"),
            Map.entry("OrderExpireCmd", "lifecycle"),
            Map.entry("OrderCloseCmd", "lifecycle"),
            Map.entry("OrderReplaceRequestCmd", "lifecycle"),
            Map.entry("OrderReplaceCmd", "lifecycle"));

    private static final Set<String> CREATES = Set.of("OrderCreateCmd", "ExecutionCreateCmd", "OrderPlaceCmd");

    @Mock private OrderCreateCommandProcessor create;
    @Mock private ExecutionCommandProcessor fill;
    @Mock private OrderPlaceCommandProcessor place;
    @Mock private OrderLifecycleCommandProcessor lifecycle;
    @Mock private ExecutionLifecycleCommandProcessor executionLifecycle;
    @Mock private OrderMapper orderMapper;

    private CommandRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new CommandRegistry(CommandRegistrations.types(create, fill, place, lifecycle, executionLifecycle, orderMapper));
    }

    static Stream<Command> samples() {
        return CommandSamples.all().stream();
    }

    @ParameterizedTest
    @MethodSource("samples")
    void eachTypeRoutesToItsProcessor(Command command) {
        String name = command.getClass().getSimpleName();
        Execution mapped = Execution.builder().execId("EX-1").orderId("ORD-1").build();
        lenient().when(create.process(any(), any())).thenReturn(ProcessorResult.builder().success(true).orderId("ORD-1").resultId("ORD-1").build());
        lenient().when(orderMapper.toExecution(any())).thenReturn(mapped);
        lenient().when(fill.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("EX-1").order(Order.builder().orderId("ORD-1").build()).execution(mapped).build());
        lenient().when(place.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-2").build());
        lenient().when(lifecycle.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("ORD-1").action(LifecycleAction.CANCEL).build());
        lenient().when(executionLifecycle.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(true).orderId("ORD-1").resultId("EX-1").build());

        CommandType<?, ?> type = registry.find(command).orElseThrow();
        var applied = assertInstanceOf(CommandDispatch.Applied.class, type.handle(command, REST));

        assertEquals(name, type.name());
        assertEquals(CREATES.contains(name), applied.created(), name + " created");
        Map<String, Object> processors = Map.of(
                "create", create, "fill", fill, "place", place, "lifecycle", lifecycle, "executionLifecycle", executionLifecycle);
        String expected = PROCESSOR.get(name);
        processors.forEach((key, processor) -> {
            if (!key.equals(expected)) {
                verifyNoInteractions(processor);
            }
        });
        switch (expected) {
            case "create" -> verify(create).process(any(), any());
            case "fill" -> verify(fill).process(any(), any());
            case "place" -> verify(place).process(any(), any());
            case "lifecycle" -> verify(lifecycle).process(command, REST.receivedAt());
            case "executionLifecycle" -> verify(executionLifecycle).process(command, REST.receivedAt());
            default -> throw new AssertionError("no processor for " + name);
        }
    }

    @Test
    void refusalProblemTypes() {
        for (Command command : CommandSamples.all()) {
            String name = command.getClass().getSimpleName();
            Optional<URI> expected = switch (name) {
                case "OrderPlaceCmd" -> Optional.of(URI.create("urn:oms:error:placement-refused"));
                case "ExecutionBustCmd", "ExecutionWhackCmd", "ExecutionCorrectCmd" ->
                        Optional.of(URI.create("urn:oms:error:execution-refused"));
                default -> Optional.empty();
            };
            assertEquals(expected, registry.refusalProblemType(command), name);
        }
    }

    /** SPEC-0135 AC-3: the six types the venue reports facts with are kept, the other nine are final. */
    @Test
    void refusalPolicyOfEachType() {
        Set<String> kept = Set.of("ExecutionCreateCmd", "OrderAcceptCmd", "OrderRejectCmd", "OrderCancelCmd",
                "OrderCancelRejectCmd", "OrderReplaceCmd");
        assertEquals(15, CommandSamples.all().size());
        for (Command command : CommandSamples.all()) {
            String name = command.getClass().getSimpleName();
            assertEquals(kept.contains(name) ? RefusalPolicy.KEPT : RefusalPolicy.FINAL,
                    registry.find(command).orElseThrow().refusal(), name);
            assertEquals(kept.contains(name), registry.keepsRefusal(command), name);
        }
        assertEquals(false, registry.keepsRefusal(null), "an unregistered command keeps nothing");
    }

    /**
     * SPEC-0135 AC-4, AC-5: a fill refused for its stored execId is a repeat, but not a duplicate
     * commandId, which REST would answer with 409.
     */
    @Test
    void aRepeatedFillIsARepeatNotADuplicate() {
        var fillCmd = CommandSamples.all().stream()
                .filter(c -> c instanceof org.omslab.common.model.cmd.ExecutionCreateCmd).findFirst().orElseThrow();
        lenient().when(orderMapper.toExecution(any())).thenReturn(Execution.builder().execId("EX-1").orderId("ORD-1").build());
        lenient().when(fill.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(false).alreadyApplied(true).orderId("ORD-1")
                .errorMessage("Execution already applied: orderId=ORD-1, execId=EX-1").build());

        var refused = assertInstanceOf(CommandDispatch.Refused.class, registry.find(fillCmd).orElseThrow().handle(fillCmd, REST));

        assertTrue(refused.isRepeat());
        assertTrue(refused.alreadyApplied());
        assertEquals(false, refused.duplicate());
        assertEquals("Execution already applied: orderId=ORD-1, execId=EX-1", refused.reason());
        assertEquals("Execution processing failed: Execution already applied: orderId=ORD-1, execId=EX-1", refused.message());
    }

    /** A duplicate commandId is a repeat too; a plain refusal is not. */
    @Test
    void duplicateIsARepeatAndAPlainRefusalIsNot() {
        assertTrue(new CommandDispatch.Refused("ORD-1", "dup", true, "C-1", "dup").isRepeat());
        assertEquals(false, new CommandDispatch.Refused("ORD-1", "no", false, "C-1", "no").isRepeat());
        assertEquals(false, new CommandDispatch.Refused("ORD-1", "no", false, "C-1", "no", true).isRepeat());
    }

    /** SPEC-0205: every type of command on an order passes a conflict on, and it is no repeat. */
    @Test
    void aConflictIsPassedOnAndIsNoRepeat() {
        var conflict = new org.omslab.core.service.RepeatConflict("commandId", "C-1", "other content");
        var result = ProcessorResult.builder().success(false).orderId("ORD-1").errorMessage("other content").conflict(conflict).build();
        lenient().when(orderMapper.toExecution(any())).thenReturn(Execution.builder().execId("EX-1").orderId("ORD-1").build());
        lenient().when(fill.process(any(), any())).thenReturn(result);
        lenient().when(place.process(any(), any())).thenReturn(result);
        lenient().when(lifecycle.process(any(), any())).thenReturn(result);
        lenient().when(executionLifecycle.process(any(), any())).thenReturn(result);

        for (Command command : CommandSamples.all()) {
            if (command instanceof org.omslab.common.model.cmd.OrderCreateCmd) {
                continue;
            }
            var refused = assertInstanceOf(
                    CommandDispatch.Refused.class, registry.find(command).orElseThrow().handle(command, REST));
            assertEquals(conflict, refused.conflict(), command.getClass().getSimpleName());
            assertEquals(false, refused.isRepeat(), command.getClass().getSimpleName());
        }
    }

    /** SPEC-0135: an entry cannot be built without deciding what becomes of its refusal. */
    @Test
    void missingRefusal_isNamedWithTheType() {
        var builder = CommandType.of(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class)
                .fromAvro(m -> new OrderAcceptCmd())
                .orderId(OrderAcceptCmd::getOrderId)
                .handler((c, origin) -> null)
                .roles();

        var e = assertThrows(NullPointerException.class, builder::build);

        assertEquals("refusal of OrderAcceptCmd", e.getMessage());
    }

    @Test
    void orderIdOfEachType() {
        for (Command command : CommandSamples.all()) {
            assertEquals(CommandSamples.orderIdOf(command), registry.orderIdOf(command), command.getClass().getSimpleName());
        }
    }

    @Test
    void duplicateModelClass_isRejectedNamingTheType() {
        List<CommandType<?, ?>> types = List.of(
                entry(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class),
                entry(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderCancelCmd.class));

        var e = assertThrows(IllegalStateException.class, () -> new CommandRegistry(types));

        assertTrue(e.getMessage().contains("OrderAcceptCmd"), e.getMessage());
    }

    @Test
    void duplicateAvroClass_isRejectedNamingTheType() {
        List<CommandType<?, ?>> types = List.of(
                entry(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class),
                entry(OrderCancelCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class));

        var e = assertThrows(IllegalStateException.class, () -> new CommandRegistry(types));

        assertTrue(e.getMessage().contains("OrderAcceptCmd"), e.getMessage());
    }

    @Test
    void unregisteredRecord_isUnsupportedWithTheUnchangedMessage() {
        var quote = new org.omslab.common.model.msg.QuoteCreateCmd();

        var e = assertThrows(IllegalArgumentException.class, () -> registry.fromAvro(quote));

        assertEquals("Unsupported command type: org.omslab.common.model.msg.QuoteCreateCmd", e.getMessage());
    }

    @Test
    void missingPart_isNamedWithTheType() {
        var builder = CommandType.of(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class)
                .fromAvro(m -> new OrderAcceptCmd())
                .orderId(OrderAcceptCmd::getOrderId);

        var e = assertThrows(NullPointerException.class, builder::build);

        assertEquals("handler of OrderAcceptCmd", e.getMessage());
    }

    /** SPEC-0098: an entry cannot be built without deciding who may send it over REST. */
    @Test
    void missingRoles_isNamedWithTheType() {
        var builder = CommandType.of(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class)
                .fromAvro(m -> new OrderAcceptCmd())
                .orderId(OrderAcceptCmd::getOrderId)
                .handler((c, origin) -> null);

        var e = assertThrows(NullPointerException.class, builder::build);

        assertEquals("roles of OrderAcceptCmd", e.getMessage());
        assertEquals(java.util.Set.of(), builder.roles().refusal(RefusalPolicy.FINAL).build().roles(), "an empty set is allowed: not sendable over REST");
    }

    private static <C extends Command, R extends org.apache.avro.specific.SpecificRecord> CommandType<C, R> entry(
            Class<C> model, Class<R> avro) {
        return CommandType.of(model, avro)
                .fromAvro(r -> null)
                .orderId(c -> null)
                .handler((c, origin) -> null)
                .roles()
                .refusal(RefusalPolicy.FINAL)
                .build();
    }
}
