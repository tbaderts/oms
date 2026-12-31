package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import org.omslab.common.orchestration.TaskOrchestrator;
import org.omslab.common.orchestration.TaskPipeline;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.command.OrderCreateCommandProcessor;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import org.omslab.core.testsupport.MockedProcessors;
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
                List.of("CheckExpectedOrderVersionTask", "ValidateOrderTask", "AssignOrderIdTask", "AssignExpireTimeTask",
                        "SetOrderStateTask", "PersistOrderTask", "PublishOrderEventTask"));
    }

    @Test
    void orderPlacementPipelineRunsItsDeclaredSequence() {
        assertRuns(OrderPlaceCommandProcessor.class, OrderPlaceCommandProcessor::pipeline,
                "OrderPlacementPipeline",
                List.of("PlaceOrderTask", "DeduplicateCommandTask", "CheckExpectedOrderVersionTask", "ValidatePlacementTask",
                        "BuildMarketOrderTask", "SetOrderStateTask", "PersistOrderTask", "PublishOrderEventTask",
                        "RecordPlacementTask"));
    }

    @Test
    void orderLifecyclePipelineRunsItsDeclaredSequence() {
        assertRuns(OrderLifecycleCommandProcessor.class, OrderLifecycleCommandProcessor::pipeline,
                "OrderLifecyclePipeline",
                List.of("LoadOrderTask", "DeduplicateCommandTask", "CheckExpectedOrderVersionTask",
                        "ValidateLifecycleActionTask", "ApplyLifecycleActionTask", "SaveOrderTask",
                        "PublishOrderEventTask", "FanOutToChildrenTask", "RippleToParentTask"));
    }

    @Test
    void executionProcessingPipelineRunsItsDeclaredSequence() {
        assertRuns(ExecutionCommandProcessor.class, ExecutionCommandProcessor::pipeline,
                "ExecutionProcessingPipeline",
                List.of("DeduplicateCommandTask", "DeduplicateExecutionTask", "CheckExpectedOrderVersionTask",
                        "ValidateExecutionTask", "CalculateOrderQuantitiesTask", "DetermineOrderStateTask", "PersistExecutionTask",
                        "UpdateOrderTask", "PublishExecutionEventTask", "StageOrderExecutionTask", "RippleToParentTask"));
    }

    @Test
    void executionLifecyclePipelineRunsItsDeclaredSequence() {
        assertRuns(ExecutionLifecycleCommandProcessor.class, ExecutionLifecycleCommandProcessor::pipeline,
                "ExecutionLifecyclePipeline",
                List.of("DeduplicateCommandTask", "CheckExpectedOrderVersionTask", "ValidateExecutionLifecycleTask",
                        "ApplyExecutionLifecycleTask", "RecordExecutionLifecycleTask", "StageOrderExecutionTask",
                        "RippleToParentTask"));
    }

    private static <P> void assertRuns(
            Class<P> processorType,
            Function<P, TaskPipeline<OrderTaskContext>> declaration,
            String pipelineName,
            List<String> expected) {
        P processor = MockedProcessors.build(processorType).processor();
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
