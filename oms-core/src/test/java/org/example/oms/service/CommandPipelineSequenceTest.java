package org.example.oms.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import org.example.common.orchestration.ConditionalTask;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskPipeline;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.Test;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

/**
 * Pins the task sequence of each of the five command pipelines (SPEC-0108). The processor's
 * {@code pipeline()} declaration is the only source of that order; this test runs each declaration
 * through a real orchestrator and reads the sequence back from the {@code task <name>} observations
 * under {@code pipeline <name>}.
 *
 * <p>Inserting a task into a pipeline means editing the processor's {@code pipeline()} list and the
 * pinned sequence here, together.
 */
class CommandPipelineSequenceTest {

    @Test
    void orderCreationPipelineRunsItsDeclaredSequence() {
        assertRuns(OrderCreateCommandProcessor.class, OrderCreateCommandProcessor::pipeline,
                "OrderCreationPipeline",
                List.of("CheckExpectedVersionTask", "ValidateOrderTask", "AssignOrderIdTask", "AssignExpireTimeTask",
                        "SetOrderStateTask", "PersistOrderTask", "PublishOrderEventTask"));
    }

    @Test
    void orderPlacementPipelineRunsItsDeclaredSequence() {
        assertRuns(OrderPlaceCommandProcessor.class, OrderPlaceCommandProcessor::pipeline,
                "OrderPlacementPipeline",
                List.of("PlaceOrderTask", "DeduplicateCommandTask", "CheckExpectedVersionTask", "ValidatePlacementTask",
                        "BuildMarketOrderTask", "SetOrderStateTask", "PersistOrderTask", "PublishOrderEventTask",
                        "RecordPlacementTask"));
    }

    @Test
    void orderLifecyclePipelineRunsItsDeclaredSequence() {
        assertRuns(OrderLifecycleCommandProcessor.class, OrderLifecycleCommandProcessor::pipeline,
                "OrderLifecyclePipeline",
                List.of("LoadOrderTask", "DeduplicateCommandTask", "CheckExpectedVersionTask",
                        "ValidateLifecycleActionTask", "ApplyLifecycleActionTask", "SaveOrderTask",
                        "PublishOrderEventTask", "FanOutToChildrenTask", "RippleToParentTask"));
    }

    @Test
    void executionProcessingPipelineRunsItsDeclaredSequence() {
        assertRuns(ExecutionCommandProcessor.class, ExecutionCommandProcessor::pipeline,
                "ExecutionProcessingPipeline",
                List.of("DeduplicateCommandTask", "CheckExpectedVersionTask", "ValidateExecutionTask",
                        "CalculateOrderQuantitiesTask", "DetermineOrderStateTask", "PersistExecutionTask",
                        "UpdateOrderTask", "PublishExecutionEventTask", "ProjectTask", "RippleToParentTask"));
    }

    @Test
    void executionLifecyclePipelineRunsItsDeclaredSequence() {
        assertRuns(ExecutionLifecycleCommandProcessor.class, ExecutionLifecycleCommandProcessor::pipeline,
                "ExecutionLifecyclePipeline",
                List.of("DeduplicateCommandTask", "CheckExpectedVersionTask", "ValidateExecutionLifecycleTask",
                        "ApplyExecutionLifecycleTask", "RecordExecutionLifecycleTask", "ProjectTask",
                        "RippleToParentTask"));
    }

    private static <P> void assertRuns(
            Class<P> processorType,
            Function<P, TaskPipeline<OrderTaskContext>> declaration,
            String pipelineName,
            List<String> expected) {
        P processor = withMockedDependencies(processorType);
        Recorder recorded = new Recorder();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorded);

        TaskOrchestrator.PipelineResult result =
                new TaskOrchestrator(registry).execute(declaration.apply(processor), new OrderTaskContext());

        assertEquals(true, result.isSuccess(), () -> "pipeline failed: " + result);
        List<Observation.Context> pipelines = recorded.named(TaskOrchestrator.PIPELINE_OBSERVATION);
        assertEquals(1, pipelines.size(), "one pipeline observation");
        Observation.Context pipeline = pipelines.getFirst();
        assertEquals("pipeline " + pipelineName, pipeline.getContextualName());
        List<String> tasks = recorded.named(TaskOrchestrator.TASK_OBSERVATION).stream()
                .filter(task -> task.getParentObservation() != null
                        && task.getParentObservation().getContextView() == pipeline)
                .map(Observation.Context::getContextualName)
                .toList();
        assertEquals(expected.stream().map(name -> "task " + name).toList(), tasks);
    }

    /**
     * The processor built through its one constructor, with a mock for every dependency. Each task
     * mock keeps its real name (the inline mock maker keeps the real class), succeeds, and, if
     * conditional, always runs.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <P> P withMockedDependencies(Class<P> processorType) {
        Constructor<?>[] constructors = processorType.getConstructors();
        assertEquals(1, constructors.length, processorType + " has one constructor");
        Constructor<?> constructor = constructors[0];
        Object[] arguments = new Object[constructor.getParameterCount()];
        Class<?>[] types = constructor.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            Object dependency = mock(types[i]);
            if (dependency instanceof Task task) {
                try {
                    when(task.getName()).thenCallRealMethod();
                    when(task.execute(any())).thenAnswer(call -> TaskResult.success(task.getName()));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                if (dependency instanceof ConditionalTask conditional) {
                    when(conditional.shouldExecute(any())).thenReturn(true);
                }
            }
            arguments[i] = dependency;
        }
        try {
            return (P) constructor.newInstance(arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Keeps every stopped observation, in the order they stopped. */
    static final class Recorder implements ObservationHandler<Observation.Context> {
        private final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

        @Override
        public void onStop(Observation.Context context) {
            stopped.add(context);
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
            return true;
        }

        List<Observation.Context> named(String name) {
            return stopped.stream().filter(c -> name.equals(c.getName())).toList();
        }
    }
}
