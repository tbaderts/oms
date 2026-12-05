package org.example.common.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.micrometer.observation.ObservationRegistry;

/**
 * A pipeline's declaration is the only source of its task order (SPEC-0108): a malformed
 * declaration is refused when it is built.
 */
class TaskPipelineTest {

    /** A task with a name, for declarations. */
    record Named(String name) implements Task<TaskContext> {
        @Override
        public TaskResult execute(TaskContext context) {
            return TaskResult.success(name);
        }

        @Override
        public String getName() {
            return name;
        }
    }

    @Test
    void rejectsEmptyDeclaration() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> TaskPipeline.<TaskContext>builder("EmptyPipeline").build());

        assertEquals("Pipeline 'EmptyPipeline' declares no tasks", thrown.getMessage());
    }

    @Test
    void rejectsNullTask() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> TaskPipeline.<TaskContext>builder("NullPipeline")
                        .addTask(new Named("A"))
                        .addTask(new Named("B"))
                        .addTask(null)
                        .build());

        assertEquals("Pipeline 'NullPipeline': task at position 3 is null", thrown.getMessage());
    }

    @Test
    void rejectsSameTaskTwice() {
        Named save = new Named("SaveOrderTask");

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> TaskPipeline.<TaskContext>create("TwicePipeline")
                        .addTasks(new Named("A"), save, new Named("B"), save)
                        .build());

        assertEquals("Pipeline 'TwicePipeline' declares SaveOrderTask twice (positions 2 and 4)", thrown.getMessage());
    }

    @Test
    void declarationOrderAloneDecidesExecutionOrder() {
        List<String> ran = new ArrayList<>();
        Task<TaskContext> a = recording("A", ran);
        Task<TaskContext> b = recording("B", ran);
        TaskOrchestrator orchestrator = new TaskOrchestrator();

        orchestrator.execute(TaskPipeline.of("P", a, b), new TaskContext());
        assertEquals(List.of("A", "B"), ran);

        ran.clear();
        orchestrator.execute(TaskPipeline.of("P", b, a), new TaskContext());
        assertEquals(List.of("B", "A"), ran);
    }

    private static Task<TaskContext> recording(String name, List<String> ran) {
        return new Task<>() {
            @Override
            public TaskResult execute(TaskContext context) {
                ran.add(name);
                return TaskResult.success(name);
            }

            @Override
            public String getName() {
                return name;
            }
        };
    }

    @Test
    void orchestratorRefusesMalformedPipelineBeforeRunningAnything() {
        List<String> ran = new ArrayList<>();
        Task<TaskContext> once = context -> {
            ran.add("once");
            return TaskResult.success("once");
        };
        // Assembled with create() and never built: the orchestrator checks it before it runs.
        TaskPipeline<TaskContext> twice = TaskPipeline.<TaskContext>create("TwicePipeline").addTask(once).addTask(once);
        RecordingObservationHandler recorded = new RecordingObservationHandler();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(recorded);

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> new TaskOrchestrator(registry).execute(twice, new TaskContext()));

        assertTrue(thrown.getMessage().startsWith("Pipeline 'TwicePipeline' declares "), thrown.getMessage());
        assertTrue(thrown.getMessage().endsWith(" twice (positions 1 and 2)"), thrown.getMessage());
        assertEquals(List.of(), ran, "no task ran");
        assertEquals(List.of(), recorded.stopped(), "no observation was recorded");
    }

    @Test
    void ofBuildsAValidDeclarationThatStopsOnFailure() {
        Named a = new Named("A");
        Named b = new Named("B");

        TaskPipeline<TaskContext> pipeline = TaskPipeline.of("P", a, b);

        assertEquals("P", pipeline.getName());
        assertEquals(List.of(a, b), pipeline.getTasks());
        assertTrue(pipeline.isStopOnFailure());
        assertThrows(IllegalArgumentException.class, () -> TaskPipeline.<TaskContext>of("Empty"));
    }
}
