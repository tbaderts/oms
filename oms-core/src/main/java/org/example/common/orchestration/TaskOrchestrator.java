package org.example.common.orchestration;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.Getter;

/**
 * Orchestrates the execution of a pipeline of tasks. Tasks are executed in the order they are added
 * to the pipeline. Supports conditional task execution, error handling, and result aggregation.
 *
 * <p>Each pipeline run is an {@value #PIPELINE_OBSERVATION} observation and each task reached an
 * {@value #TASK_OBSERVATION} observation inside it (SPEC-0082), so a trace shows {@code pipeline
 * <name>} with one {@code task <name>} span per task, and Micrometer times both, tagged with the
 * pipeline, the task, the {@code outcome} and, on failure, the {@code error} class. A failed task is
 * recorded as an error on both observations; the results returned are unchanged.
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/execution-reporting.md">Execution Reporting - Task Pipeline Pattern</a>
 */
@Component
public class TaskOrchestrator {

    private static final Logger logger = LoggerFactory.getLogger(TaskOrchestrator.class);

    /** Observation, timer and span-name prefix of a pipeline run. */
    public static final String PIPELINE_OBSERVATION = "oms.pipeline";

    /** Observation, timer and span-name prefix of one task in a pipeline run. */
    public static final String TASK_OBSERVATION = "oms.task";

    static final String KEY_PIPELINE = "oms.pipeline";
    static final String KEY_TASK = "oms.task";
    static final String KEY_OUTCOME = "outcome";

    private final ObservationRegistry observationRegistry;

    /** Without observations, for tests and callers outside Spring. */
    public TaskOrchestrator() {
        this(ObservationRegistry.NOOP);
    }

    @Autowired
    public TaskOrchestrator(ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;
    }

    /**
     * Carries a task's failure message to its observation when the task failed without an exception
     * ({@link TaskResult#failed(String, String)}). Never thrown, and captures no stack trace: it
     * exists only so the span records an error and the timer an {@code error} tag.
     */
    public static final class TaskFailureException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TaskFailureException(String taskName, String message) {
            super(taskName + " failed: " + message, null, false, false);
        }
    }

    /** Represents the overall result of a pipeline execution. */
    @Getter
    public static class PipelineResult {
        private final List<TaskResult> taskResults;
        private final boolean success;
        private final Duration executionTime;
        private final String pipelineName;

        public PipelineResult(
                String pipelineName,
                List<TaskResult> taskResults,
                boolean success,
                Duration executionTime) {
            this.pipelineName = pipelineName;
            this.taskResults = new ArrayList<>(taskResults);
            this.success = success;
            this.executionTime = executionTime;
        }

        public boolean hasFailures() {
            return taskResults.stream().anyMatch(TaskResult::isFailed);
        }

        public boolean hasWarnings() {
            return taskResults.stream().anyMatch(r -> r.getStatus() == TaskResult.Status.WARNING);
        }

        public long getSkippedCount() {
            return taskResults.stream().filter(TaskResult::isSkipped).count();
        }

        public long getSuccessCount() {
            return taskResults.stream().filter(TaskResult::isSuccess).count();
        }

        public long getFailedCount() {
            return taskResults.stream().filter(TaskResult::isFailed).count();
        }

        @Override
        public String toString() {
            return String.format(
                    "PipelineResult[pipeline=%s, success=%s, duration=%dms, total=%d, success=%d,"
                            + " failed=%d, skipped=%d]",
                    pipelineName,
                    success,
                    executionTime.toMillis(),
                    taskResults.size(),
                    getSuccessCount(),
                    getFailedCount(),
                    getSkippedCount());
        }
    }

    /**
     * Executes a pipeline of tasks in sequence.
     *
     * @param pipeline the pipeline to execute
     * @param context the task context
     * @param <T> the type of the task context
     * @return the pipeline execution result
     * @throws IllegalArgumentException if the pipeline's declaration is malformed ({@link
     *     TaskPipeline#validate()}); then no task runs and nothing is observed
     */
    public <T extends TaskContext> PipelineResult execute(TaskPipeline<T> pipeline, T context) {
        pipeline.validate();
        logger.info("Starting pipeline execution: {}", pipeline.getName());
        Instant startTime = Instant.now();

        Observation observation = Observation.createNotStarted(PIPELINE_OBSERVATION, observationRegistry)
                .contextualName("pipeline " + pipeline.getName())
                .lowCardinalityKeyValue(KEY_PIPELINE, pipeline.getName())
                .start();

        List<TaskResult> results = new ArrayList<>();
        boolean overallSuccess = true;
        Throwable failure = null;

        try (Observation.Scope scope = observation.openScope()) {
            for (Task<T> task : pipeline.getTasks()) {
                TaskResult result = executeTask(pipeline.getName(), task, context);
                results.add(result);

                logger.debug(
                        "Task {} completed with status: {}", task.getName(), result.getStatus());

                if (result.isFailed()) {
                    overallSuccess = false;
                    if (failure == null) {
                        failure = failureOf(result);
                    }
                    if (pipeline.isStopOnFailure()) {
                        logger.warn("Pipeline stopped due to task failure: {}", task.getName());
                        break;
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Unexpected error during pipeline execution", e);
            overallSuccess = false;
            failure = e;
        } finally {
            context.lowCardinalityObservationKeys().forEach(observation::lowCardinalityKeyValue);
            context.highCardinalityObservationKeys().forEach(observation::highCardinalityKeyValue);
            observation.lowCardinalityKeyValue(KEY_OUTCOME, overallSuccess ? "success" : "failure");
            if (failure != null) {
                observation.error(failure);
            }
            observation.stop();
        }

        Duration executionTime = Duration.between(startTime, Instant.now());
        PipelineResult pipelineResult =
                new PipelineResult(pipeline.getName(), results, overallSuccess, executionTime);

        logger.info("Pipeline execution completed: {}", pipelineResult);
        return pipelineResult;
    }

    /**
     * Runs one task inside its own observation, a child of the pipeline's, and records the outcome
     * and any failure on it.
     */
    private <T extends TaskContext> TaskResult executeTask(String pipelineName, Task<T> task, T context) {
        Observation observation = Observation.createNotStarted(TASK_OBSERVATION, observationRegistry)
                .contextualName("task " + task.getName())
                .lowCardinalityKeyValue(KEY_PIPELINE, pipelineName)
                .lowCardinalityKeyValue(KEY_TASK, task.getName())
                .start();
        TaskResult result = null;
        try (Observation.Scope scope = observation.openScope()) {
            result = executeTask(task, context);
            return result;
        } finally {
            String outcome = result == null || result.isFailed()
                    ? "failure"
                    : result.getStatus().name().toLowerCase(Locale.ROOT);
            observation.lowCardinalityKeyValue(KEY_OUTCOME, outcome);
            if (result != null && result.isFailed()) {
                observation.error(failureOf(result));
            }
            observation.stop();
        }
    }

    private static Throwable failureOf(TaskResult result) {
        return result.getException()
                .<Throwable>map(e -> e)
                .orElseGet(() -> new TaskFailureException(result.getTaskName(), result.getMessage()));
    }

    /**
     * Executes a single task with precondition checking and error handling.
     *
     * @param task the task to execute
     * @param context the task context
     * @param <T> the type of the task context
     * @return the task execution result
     */
    private <T extends TaskContext> TaskResult executeTask(Task<T> task, T context) {
        String taskName = task.getName();
        logger.debug("Executing task: {}", taskName);

        try {
            // Check precondition for conditional tasks
            if (task instanceof ConditionalTask) {
                ConditionalTask<T> conditionalTask = (ConditionalTask<T>) task;
                if (!conditionalTask.shouldExecute(context)) {
                    String skipReason = conditionalTask.getSkipReason(context);
                    logger.info("Task {} skipped: {}", taskName, skipReason);
                    return TaskResult.skipped(taskName, skipReason);
                }
            }

            // Execute the task
            TaskResult result = task.execute(context);
            return result != null ? result : TaskResult.success(taskName);

        } catch (TaskExecutionException e) {
            logger.error("Task execution failed: {}", taskName, e);
            return TaskResult.failed(taskName, e);

        } catch (Exception e) {
            logger.error("Unexpected error in task: {}", taskName, e);
            return TaskResult.failed(taskName, e);
        }
    }
}
