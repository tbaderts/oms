package org.example.common.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.example.common.orchestration.RecordingObservationHandler.high;
import static org.example.common.orchestration.RecordingObservationHandler.low;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

/**
 * The orchestrator's pipeline and task observations (SPEC-0082): nesting, key values, outcome and
 * error, and the timers they produce.
 */
class TaskOrchestratorObservationTest {

    private RecordingObservationHandler recorded;
    private MeterRegistry meters;
    private TaskOrchestrator orchestrator;

    /** A context that supplies observation keys, as OrderTaskContext does. */
    static final class KeyedContext extends TaskContext {
        @Override
        public Map<String, String> lowCardinalityObservationKeys() {
            return Map.of("oms.command_type", "TestCmd");
        }

        @Override
        public Map<String, String> highCardinalityObservationKeys() {
            return Map.of("oms.order_id", "ORD-1", "oms.correlation_id", "CORR-1");
        }
    }

    record Fixed(String name, TaskResult result) implements Task<TaskContext> {
        @Override
        public TaskResult execute(TaskContext context) {
            return result;
        }

        @Override
        public String getName() {
            return name;
        }
    }

    record Throwing(String name) implements Task<TaskContext> {
        @Override
        public TaskResult execute(TaskContext context) throws TaskExecutionException {
            throw new TaskExecutionException(name, "boom");
        }

        @Override
        public String getName() {
            return name;
        }
    }

    @BeforeEach
    void setUp() {
        recorded = new RecordingObservationHandler();
        meters = new SimpleMeterRegistry();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorded);
        registry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
        orchestrator = new TaskOrchestrator(registry);
    }

    @SafeVarargs
    private TaskPipeline<TaskContext> pipeline(String name, Task<TaskContext>... tasks) {
        return TaskPipeline.<TaskContext>create(name).addTasks(tasks).stopOnFailure(true);
    }

    /**
     * SPEC-0134: a failure of the orchestrator's own machinery (here an observation handler) is not a
     * task result. Returned as a failed pipeline with no failed task, a processor would take it for a
     * refusal; it is thrown.
     */
    @Test
    void failureOutsideATaskIsThrownNotReturned() {
        IllegalStateException broken = new IllegalStateException("handler broken");
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onScopeOpened(Observation.Context context) {
                if ("oms.task".equals(context.getName())) {
                    throw broken;
                }
            }
        });
        TaskPipeline<TaskContext> pipeline = pipeline("P", new Fixed("A", TaskResult.success("A")));

        assertSame(broken, assertThrows(IllegalStateException.class,
                () -> new TaskOrchestrator(registry).execute(pipeline, new KeyedContext())));
    }

    /**
     * SPEC-0141: a task's exception is a DEBUG line naming the task and the context's ids; the one line at
     * ERROR, with the stack trace, is the dispatcher's.
     */
    @Test
    void taskFailureIsADebugLineWithTheContextIds() {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(TaskOrchestrator.class);
        Level level = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        logs.start();
        logger.addAppender(logs);
        try {
            orchestrator.execute(pipeline("P", new Throwing("A")), new KeyedContext());
        } finally {
            logger.detachAppender(logs);
            logger.setLevel(level);
        }

        assertTrue(logs.list.stream().allMatch(event -> event.getLevel() == Level.DEBUG), () -> logs.list.toString());
        assertTrue(logs.list.stream().allMatch(event -> event.getThrowableProxy() == null), "no stack trace here");
        List<String> failed = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.startsWith("Task A failed")).toList();
        assertEquals(1, failed.size(), () -> logs.list.toString());
        String line = failed.getFirst();
        assertTrue(line.contains("oms.order_id=ORD-1"), line);
        assertTrue(line.contains("oms.correlation_id=CORR-1"), line);
    }

    @Test
    void pipelineAndTaskObservationsAreNested() {
        TaskOrchestrator.PipelineResult result = orchestrator.execute(
                pipeline("P", new Fixed("A", TaskResult.success("A")), new Fixed("B", TaskResult.success("B"))),
                new KeyedContext());

        assertTrue(result.isSuccess());
        Observation.Context pipeline = recorded.only("oms.pipeline");
        assertEquals("pipeline P", pipeline.getContextualName());
        assertEquals("P", low(pipeline, "oms.pipeline").orElseThrow());
        assertEquals("success", low(pipeline, "outcome").orElseThrow());
        assertEquals("TestCmd", low(pipeline, "oms.command_type").orElseThrow());
        assertEquals("ORD-1", high(pipeline, "oms.order_id").orElseThrow());
        assertEquals("CORR-1", high(pipeline, "oms.correlation_id").orElseThrow());

        List<Observation.Context> tasks = recorded.named("oms.task");
        assertEquals(List.of("task A", "task B"), tasks.stream().map(Observation.Context::getContextualName).toList());
        for (Observation.Context task : tasks) {
            assertNotNull(task.getParentObservation(), "task observation has no parent");
            assertSame(pipeline, task.getParentObservation().getContextView());
            assertEquals("P", low(task, "oms.pipeline").orElseThrow());
            assertEquals("success", low(task, "outcome").orElseThrow());
            assertNull(task.getError());
        }
    }

    @Test
    void skippedTaskIsObservedWithOutcomeSkipped() {
        ConditionalTask<TaskContext> skipped = new ConditionalTask<>() {
            @Override
            public java.util.function.Predicate<TaskContext> getPrecondition() {
                return context -> false;
            }

            @Override
            public TaskResult execute(TaskContext context) {
                return TaskResult.success("S");
            }

            @Override
            public String getName() {
                return "S";
            }
        };

        orchestrator.execute(pipeline("P", skipped), new TaskContext());

        assertEquals("skipped", low(recorded.only("oms.task"), "outcome").orElseThrow());
    }

    @Test
    void taskExceptionIsRecordedOnObservation() {
        orchestrator.execute(pipeline("P", new Throwing("T")), new TaskContext());

        Observation.Context task = recorded.only("oms.task");
        assertEquals("failure", low(task, "outcome").orElseThrow());
        assertInstanceOf(TaskExecutionException.class, task.getError());

        Observation.Context pipeline = recorded.only("oms.pipeline");
        assertEquals("failure", low(pipeline, "outcome").orElseThrow());
        assertInstanceOf(TaskExecutionException.class, pipeline.getError());
    }

    @Test
    void failedResultWithoutExceptionIsRecordedAsTaskFailure() {
        orchestrator.execute(
                pipeline("P", new Fixed("V", TaskResult.failed("V", "Symbol is required"))), new TaskContext());

        Observation.Context task = recorded.only("oms.task");
        assertEquals("failure", low(task, "outcome").orElseThrow());
        TaskOrchestrator.TaskFailureException failure =
                assertInstanceOf(TaskOrchestrator.TaskFailureException.class, task.getError());
        assertTrue(failure.getMessage().contains("Symbol is required"), failure.getMessage());
        assertEquals(0, failure.getStackTrace().length, "the carrier exception must not capture a stack trace");
        assertInstanceOf(TaskOrchestrator.TaskFailureException.class, recorded.only("oms.pipeline").getError());
    }

    @Test
    void timersTaggedByPipelineTaskAndOutcome() {
        orchestrator.execute(pipeline("P", new Fixed("A", TaskResult.success("A"))), new KeyedContext());
        orchestrator.execute(pipeline("P", new Fixed("A", TaskResult.failed("A", "no"))), new KeyedContext());

        assertEquals(1, meters.get("oms.pipeline").tags("oms.pipeline", "P", "outcome", "success").timer().count());
        assertEquals(1, meters.get("oms.pipeline").tags("oms.pipeline", "P", "outcome", "failure").timer().count());
        assertEquals(1, meters.get("oms.task").tags("oms.task", "A", "outcome", "success").timer().count());
        assertEquals(1, meters.get("oms.task").tags("oms.task", "A", "outcome", "failure").timer().count());
        assertEquals(
                1,
                meters.get("oms.task").tags("oms.task", "A", "error", "TaskFailureException").timer().count());

        // Business ids are high-cardinality keys: never metric tags.
        meters.getMeters().forEach(m -> assertFalse(
                m.getId().getTags().stream().anyMatch(t -> t.getKey().equals("oms.order_id")
                        || t.getKey().equals("oms.correlation_id")),
                () -> "id tag on " + m.getId()));
    }
}
