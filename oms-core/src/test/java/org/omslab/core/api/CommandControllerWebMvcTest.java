package org.omslab.core.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.lang.reflect.Method;
import java.util.Arrays;

import io.swagger.v3.oas.annotations.Operation;
import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.CommandStatus;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.core.service.ProcessorResult;
import org.omslab.core.service.lifecycle.LifecycleAction;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.NoTransactions;
import org.omslab.core.service.command.CommandRegistrations;
import org.omslab.core.service.command.CommandRegistry;
import org.omslab.core.service.command.CommandType;
import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import jakarta.persistence.EntityManager;
import org.omslab.core.service.commandlog.CommandLogWriter;
import org.omslab.core.service.command.OrderCreateCommandProcessor;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CommandControllerWebMvcTest {

    private MockMvc mockMvc;

        @Mock
    private OrderCreateCommandProcessor orderCreateCommandProcessor;

        @Mock
    private ExecutionCommandProcessor executionCommandProcessor;

        @Mock
    private OrderMapper orderMapper;

        @Mock
    private OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;

        @Mock
    private CommandLogWriter commandLogWriter;

        @Mock
    private OrderPlaceCommandProcessor orderPlaceCommandProcessor;

        @Mock
    private ExecutionLifecycleCommandProcessor executionLifecycleCommandProcessor;

        /** The caller of every request: all four OMS roles, unless a test sets another (SPEC-0098). */
        private static void caller(org.omslab.core.security.OmsRole... roles) {
                var token = new org.springframework.security.authentication.TestingAuthenticationToken("test-caller", "n/a",
                                java.util.Arrays.stream(roles).map(org.omslab.core.security.OmsRole::authority).toArray(String[]::new));
                token.setAuthenticated(true);
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(token);
        }

        @org.junit.jupiter.api.AfterEach
        void clearCaller() {
                org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        @BeforeEach
        void setup() {
                caller(org.omslab.core.security.OmsRole.values());
                // The real dispatcher over mocked processors: routing and answers are exercised end to end.
                mockMvc = mockMvc(CommandRegistrations.types(
                                orderCreateCommandProcessor, executionCommandProcessor, orderPlaceCommandProcessor,
                                orderLifecycleCommandProcessor, executionLifecycleCommandProcessor, orderMapper));
        }

        /** The real dispatcher and controller over a real registry of these entries. */
        private MockMvc mockMvc(java.util.List<CommandType<?, ?>> types) {
                CommandRegistry registry = new CommandRegistry(types);
                CommandController commandController = new CommandController(
                                new CommandDispatcher(registry, commandLogWriter, mock(EntityManager.class), NoTransactions.manager(),
                                        org.omslab.core.service.command.BeforeTransaction.NONE, mock(org.omslab.core.service.command.HeldKeys.class), new org.omslab.core.service.command.CommandStringLimits(jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator()), tools.jackson.databind.json.JsonMapper.builder().build()), registry,
                                new org.omslab.core.security.CommandAuthorizer(registry), commandLogWriter);
                return MockMvcBuilders.standaloneSetup(commandController)
                                .setControllerAdvice(new GlobalExceptionHandler())
                                .build();
        }

    @Test
    void executeCommand_withOrderCreateCmd_returnsCreated() throws Exception {
        var result =
                ProcessorResult.builder()
                        .success(true)
                        .orderId("ORD-100")
                        .resultId("ORD-100")
                        .build();
        when(orderCreateCommandProcessor.process(any(), any())).thenReturn(result);

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("ORD-100"))
                .andExpect(jsonPath("$.status").value(CommandStatus.OK.name()));
    }

    @Test
    void executeCommand_withUnknownType_returnsBadRequest() throws Exception {
        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"UnknownCmd\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void executeCommand_withOrderAcceptCmd_returnsOk() throws Exception {
        // Accept is a lifecycle action since SPEC-0046.
        var result = ProcessorResult.builder()
                .success(true)
                .orderId("ORD-101")
                .resultId("ORD-101")
                .action(LifecycleAction.ACCEPT)
                .build();
        when(orderLifecycleCommandProcessor.process(any(), any())).thenReturn(result);

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-101\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("ORD-101"))
                .andExpect(jsonPath("$.status").value(CommandStatus.OK.name()));
    }


    @Test
    void cancelRequest_success_returns200Ok() throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder()
                        .success(true)
                        .orderId("ORD-200")
                        .resultId("ORD-200")
                        .action(LifecycleAction.CANCEL_REQUEST)
                        .build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-200\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("ORD-200"))
                .andExpect(jsonPath("$.status").value(CommandStatus.OK.name()));

        verify(orderLifecycleCommandProcessor)
                .process(org.mockito.ArgumentMatchers.isA(OrderCancelRequestCmd.class), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"OrderRejectCmd", "OrderCancelCmd", "OrderCancelRequestCmd", "OrderCancelRejectCmd"})
    void lifecycleCommand_failure_returns400Failed(String type) throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder()
                        .success(false)
                        .orderId("ORD-201")
                        .errorMessage("CANCEL not allowed for order ORD-201 in state FILLED/null")
                        .build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"" + type + "\",\"commandId\":\"C-1\",\"orderId\":\"ORD-201\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.id").value("ORD-201"))
                .andExpect(jsonPath("$.status").value(CommandStatus.FAILED.name()))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("not allowed")));
    }

    /** SPEC-0034 AC-7: the Swagger UI's order create example must satisfy the contract it documents. */
    @Test
    void swaggerOrderCreateExample_isAccepted() throws Exception {
        Method execute = CommandController.class.getMethod("executeCommand", org.omslab.common.model.cmd.Command.class);
        String example = Arrays.stream(execute.getAnnotation(Operation.class).requestBody().content()[0].examples())
                .filter(e -> "OrderCreateCmd".equals(e.name()))
                .findFirst()
                .orElseThrow()
                .value();
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-300").resultId("ORD-300").build());

        mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(example))
                .andExpect(status().isCreated());
    }

    /** SPEC-0034: sessionId is contract-required, so request validation rejects it before the processor. */
    @ParameterizedTest
    @ValueSource(strings = {"", "\"sessionId\":\"\","})
    void orderCreate_withoutSessionId_returns400ValidationFailed(String sessionField) throws Exception {
        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{" + sessionField
                                + "\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:oms:error:validation-failed"))
                .andExpect(jsonPath("$.errorCode").value("OMS-VAL-002"))
                .andExpect(jsonPath("$.errors['order.sessionId']").isNotEmpty());

        verify(orderCreateCommandProcessor, never()).process(any(), any());
    }

    /** SPEC-0150 AC-1: a string longer than its column is the sender's mistake, named with its limit. */
    @Test
    void anOverLongClOrdIdIsRefusedWith400() throws Exception {
        expectTooLong("{\"type\":\"OrderCreateCmd\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"" + "C".repeat(256)
                + "\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}",
                "order.clOrdId");

        verify(orderCreateCommandProcessor, never()).process(any(), any());
    }

    /** SPEC-0150 AC-3. */
    @ParameterizedTest
    @ValueSource(strings = {"execId", "lastMkt", "execRefId"})
    void anOverLongFillStringIsRefusedWith400(String field) throws Exception {
        var fields = new java.util.LinkedHashMap<>(java.util.Map.of("execId", "E-1", "lastMkt", "XSIM", "execRefId", "E-0"));
        fields.put(field, "x".repeat(256));
        String strings = fields.entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
                .collect(java.util.stream.Collectors.joining(","));

        expectTooLong("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"C-1\",\"execution\":{\"orderId\":\"O-1\",\"symbol\":\"AAPL\","
                + "\"lastQty\":1,\"lastPx\":1," + strings + "}}", "execution." + field);

        org.mockito.Mockito.verifyNoInteractions(executionCommandProcessor);
    }

    private void expectTooLong(String body, String path) throws Exception {
        mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:oms:error:validation-failed"))
                .andExpect(jsonPath("$.errorCode").value("OMS-VAL-002"))
                .andExpect(jsonPath("$.errors.length()").value(1))
                .andExpect(jsonPath("$.errors['" + path + "'][0]").value(org.hamcrest.Matchers.containsString("255")));

        org.mockito.Mockito.verifyNoInteractions(commandLogWriter);
    }

    /**
     * SPEC-0039 AC-4: prices and quantities carry at most 10 integer and 8 decimal digits, the
     * precision of every layer; a more precise value is refused before any processor runs.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"3.0.0\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":170.123456789,\"side\":\"BUY\"}} | order.price",
        "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"C-1\",\"apiVersion\":\"3.0.0\",\"execution\":{\"execId\":\"E1\",\"orderId\":\"O1\",\"lastQty\":1,\"lastPx\":170.123456789}} | execution.lastPx",
        "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"C-1\",\"apiVersion\":\"3.0.0\",\"execution\":{\"execId\":\"E1\",\"orderId\":\"O1\",\"lastQty\":12345678901,\"lastPx\":170}} | execution.lastQty"
    })
    void overPrecisePrice_isRejected(String body, String field) throws Exception {
        mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:oms:error:validation-failed"))
                .andExpect(jsonPath("$.errors['" + field + "']").isNotEmpty());

        verify(orderCreateCommandProcessor, never()).process(any(), any());
        verify(executionCommandProcessor, never()).process(any(), any());
    }

    /** SPEC-0046 AC-7: a commandId the order already applied is a typed 409, not a 400. */
    @Test
    void lifecycleCommand_duplicate_returns409DuplicateCommand() throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder()
                        .success(false)
                        .duplicate(true)
                        .orderId("ORD-204")
                        .action(LifecycleAction.CANCEL_REQUEST)
                        .errorMessage("Duplicate command C-1 for order ORD-204")
                        .build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCancelRequestCmd\",\"orderId\":\"ORD-204\",\"commandId\":\"C-1\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:duplicate-command"))
                .andExpect(jsonPath("$.commandId").value("C-1"))
                .andExpect(jsonPath("$.orderId").value("ORD-204"));
    }

    /** SPEC-0205 AC-7: also for a type whose refusals are a 400 problem of their own. */
    @Test
    void conflictingRepeatIs409() throws Exception {
        when(executionLifecycleCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder()
                        .success(false)
                        .conflict(new org.omslab.core.service.RepeatConflict("commandId", "C-1", "what differs"))
                        .orderId("ORD-205")
                        .errorMessage("what differs")
                        .build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"ExecutionBustCmd\",\"orderId\":\"ORD-205\",\"executionId\":\"E-1\",\"commandId\":\"C-1\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:conflicting-repeat"))
                .andExpect(jsonPath("$.detail").value("what differs"))
                .andExpect(jsonPath("$.commandId").value("C-1"))
                .andExpect(jsonPath("$.orderId").value("ORD-205"));
    }

    /** One body per command type but the create, each valid except that {@code %s} takes the place of its commandId. */
    static java.util.stream.Stream<String> commandsButTheCreate() {
        String order = "\"orderId\":\"ORD-1\"";
        String execution = order + ",\"executionId\":\"E1\"";
        return java.util.Map.ofEntries(
                        java.util.Map.entry("OrderAcceptCmd", order),
                        java.util.Map.entry("ExecutionCreateCmd", "\"execution\":{\"execId\":\"E1\",\"orderId\":\"ORD-1\",\"lastQty\":1,\"lastPx\":1}"),
                        java.util.Map.entry("OrderRejectCmd", order),
                        java.util.Map.entry("OrderCancelCmd", order),
                        java.util.Map.entry("OrderCancelRequestCmd", order),
                        java.util.Map.entry("OrderCancelRejectCmd", order),
                        java.util.Map.entry("OrderExpireCmd", order),
                        java.util.Map.entry("OrderCloseCmd", order),
                        java.util.Map.entry("OrderPlaceCmd", order + ",\"orderQty\":10"),
                        java.util.Map.entry("OrderReplaceRequestCmd", order + ",\"orderQty\":10"),
                        java.util.Map.entry("OrderReplaceCmd", order),
                        java.util.Map.entry("ExecutionBustCmd", execution),
                        java.util.Map.entry("ExecutionWhackCmd", execution),
                        java.util.Map.entry("ExecutionCorrectCmd", order + ",\"execRefId\":\"E1\",\"execId\":\"E1-C\",\"lastQty\":1,\"lastPx\":1"))
                .entrySet().stream()
                .map(type -> "{\"type\":\"" + type.getKey() + "\",%s" + type.getValue() + "}");
    }

    /** SPEC-0145 AC-1: a command without a commandId is refused by its field name, before any dispatch. */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("commandsButTheCreate")
    void aCommandWithoutCommandIdIsRefused(String body) throws Exception {
        for (String commandId : java.util.List.of("", "\"commandId\":null,", "\"commandId\":\"\",", "\"commandId\":\"  \",")) {
            mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body.formatted(commandId)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("urn:oms:error:validation-failed"))
                    .andExpect(jsonPath("$.errorCode").value("OMS-VAL-002"))
                    .andExpect(jsonPath("$.errors.length()").value(1))
                    .andExpect(jsonPath("$.errors.commandId").isNotEmpty());
        }

        org.mockito.Mockito.verifyNoInteractions(orderCreateCommandProcessor, executionCommandProcessor, orderPlaceCommandProcessor,
                orderLifecycleCommandProcessor, executionLifecycleCommandProcessor, commandLogWriter);
    }

    /** SPEC-0145 AC-2: a create is recognised by its session and client order id, so it needs no commandId. */
    @Test
    void aCreateWithoutCommandIdIsDispatched() throws Exception {
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-1").resultId("ORD-1").build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                .andExpect(status().isCreated());

        verify(orderCreateCommandProcessor).process(any(), any());
    }

    @Test
    void lifecycleCommand_concurrentUpdate_returns409() throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenThrow(new ObjectOptimisticLockingFailureException(Order.class, 1L));

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCancelCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-202\"}"))
                .andExpect(status().isConflict());
    }

    // SPEC-0027 review: a lock failure (deadlock with another command) is a retryable conflict too.
    @Test
    void lifecycleCommand_lockFailure_returns409Retryable() throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("deadlock detected"));

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCancelCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-203\"}"))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.retryable").value(true));
    }

    // SPEC-0134 AC-3: the create processor throws a concurrency failure on as the others do, so a create is retryable too.
    @Test
    void orderCreate_lockFailure_returns409Retryable() throws Exception {
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("deadlock detected"));

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.retryable").value(true));
    }

    /**
     * SPEC-0134 AC-6: a task fault is a server error, whatever failed inside the task. An
     * {@code IllegalArgumentException} thrown on its own answers 400; as the cause of a fault it must not.
     */
    @Test
    void taskFault_returns500EvenWhenItsCauseMapsTo4xx() throws Exception {
        when(orderLifecycleCommandProcessor.process(any(), any()))
                .thenThrow(new org.omslab.core.service.PipelineFaultException(
                        "OrderLifecyclePipeline", "PublishOrderEventTask",
                        new IllegalArgumentException("No execution E-1 on order ORD-204")));

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCancelCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-204\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.type").value("urn:oms:error:internal"))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"));
    }

    /** SPEC-0106 AC-2: a refused placement is a placement-refused problem detail. */
    @Test
    void placementRefusal_isPlacementRefusedProblem() throws Exception {
        when(orderPlaceCommandProcessor.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(false).orderId("ORD-300").errorMessage("Nothing left to place").build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-300\",\"orderQty\":10,\"ordType\":\"MARKET\",\"exDestination\":\"XNAS\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:oms:error:placement-refused"));
    }

    /** SPEC-0106 AC-2: a refused bust, whack or correction is an execution-refused problem detail. */
    @ParameterizedTest
    @ValueSource(strings = {
        "{\"type\":\"ExecutionBustCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-301\",\"executionId\":\"E1\"}",
        "{\"type\":\"ExecutionWhackCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-301\",\"executionId\":\"E1\"}",
        "{\"type\":\"ExecutionCorrectCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-301\",\"execRefId\":\"E1\",\"execId\":\"E1-C\",\"lastQty\":1,\"lastPx\":1}"
    })
    void executionLifecycleRefusal_isExecutionRefusedProblem(String body) throws Exception {
        when(executionLifecycleCommandProcessor.process(any(), any())).thenReturn(
                ProcessorResult.builder()
                        .success(false).orderId("ORD-301").resultId("E1").errorMessage("Execution E1 not found").build());

        mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:oms:error:execution-refused"));
    }

    /** SPEC-0106 AC-2: a placement on an unknown client order is 404 not-found. */
    @Test
    void placementNotFound_is404() throws Exception {
        when(orderPlaceCommandProcessor.process(any(), any())).thenReturn(ProcessorResult.builder()
                .success(false).notFound(true).orderId("ORD-404").errorMessage("Order not found: ORD-404").build());

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-404\",\"orderQty\":10,\"ordType\":\"MARKET\",\"exDestination\":\"XNAS\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:oms:error:not-found"));
    }

    /**
     * SPEC-0106 AC-6, changed by SPEC-0098: a type without a registry entry is refused for every role
     * (deny by default), 403 before dispatch, and is processed nowhere; the command log has it (SPEC-0146).
     */
    @Test
    void unregisteredType_returns403() throws Exception {
        MockMvc partial = mockMvc(CommandRegistrations.types(
                        orderCreateCommandProcessor, executionCommandProcessor, orderPlaceCommandProcessor,
                        orderLifecycleCommandProcessor, executionLifecycleCommandProcessor, orderMapper)
                .stream().filter(type -> !type.name().equals("OrderCloseCmd")).toList());

        partial.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCloseCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-302\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("urn:oms:error:forbidden"))
                .andExpect(jsonPath("$.detail").value("Command type OrderCloseCmd is not accepted over the command API"));

        verify(orderLifecycleCommandProcessor, never()).process(any(), any());
        verify(commandLogWriter).forbidden(any(), any(), org.mockito.ArgumentMatchers.isNull(), any()); // only a registered type names its order
        org.mockito.Mockito.verifyNoMoreInteractions(commandLogWriter);
    }

    /** SPEC-0098 AC-1, AC-4: a command the caller's roles do not allow is a 403 problem and never dispatched; SPEC-0146: it is logged. */
    @Test
    void forbiddenCommandIs403ProblemAndNeverDispatched() throws Exception {
        caller(org.omslab.core.security.OmsRole.CLIENT);

        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"C-1\",\"orderId\":\"ORD-403\"}"))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:oms:error:forbidden"))
                .andExpect(jsonPath("$.title").value("Forbidden"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Command type OrderAcceptCmd requires one of the roles [oms-venue]"));

        verify(orderLifecycleCommandProcessor, never()).process(any(), any());
        verify(commandLogWriter).forbidden(any(), any(), org.mockito.ArgumentMatchers.eq("ORD-403"),
                org.mockito.ArgumentMatchers.eq("Command type OrderAcceptCmd requires one of the roles [oms-venue]"));
        org.mockito.Mockito.verifyNoMoreInteractions(commandLogWriter);

        // Without any authentication (a test or path that bypassed the filter chain): refused too.
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        mockMvc.perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(orderCreateCommandProcessor);
    }

    /** SPEC-0097 AC-3: a REST command's principal is the authenticated caller named by the token. */
    @Test
    void restOriginCarriesTheAuthenticatedPrincipal() throws Exception {
        when(orderCreateCommandProcessor.process(any(), any()))
                .thenReturn(ProcessorResult.builder().success(true).orderId("ORD-7").resultId("ORD-7").build());
        org.springframework.security.oauth2.jwt.Jwt jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("t")
                .header("alg", "RS256").claim("preferred_username", "trader-1").subject("f3a1").build();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                        jwt, java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_oms-client")), "trader-1"));
        try {
            mockMvc.perform(post("/api/command/execute")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("X-Principal", "someone-else")
                            .content("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"principal\":\"someone-else\",\"order\":{\"sessionId\":\"S1\",\"clOrdId\":\"C7\",\"symbol\":\"AAPL\",\"account\":\"A1\",\"ordType\":\"LIMIT\",\"orderQty\":1,\"price\":1,\"side\":\"BUY\"}}"))
                    .andExpect(status().isCreated());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        org.mockito.ArgumentCaptor<org.omslab.core.service.command.CommandOrigin> origin =
                org.mockito.ArgumentCaptor.forClass(org.omslab.core.service.command.CommandOrigin.class);
        verify(commandLogWriter).applied(any(), origin.capture(), any(), any());
        org.junit.jupiter.api.Assertions.assertEquals(org.omslab.core.model.CommandSource.REST, origin.getValue().source());
        org.junit.jupiter.api.Assertions.assertEquals("trader-1", origin.getValue().principal());
    }
}
