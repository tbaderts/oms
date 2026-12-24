package org.example.common.orchestration;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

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
 * <p>A task fails in one of two ways, and the orchestrator returns a failed result for both: it
 * refuses, by returning {@code TaskResult.failed(name, message)}, or it throws. An exception a task
 * throws is returned in the result; tasks do not catch, log and wrap it themselves. What a failed
 * result means to the caller (answer a refusal, throw a fault on) is the caller's decision, and so is
 * the line at INFO or above that says it: the orchestrator logs its steps at DEBUG only (SPEC-0141).
 *
 * <p>A failure that is not a task's (the orchestrator's own bookkeeping, an observation handler) is
 * no task result: it is thrown, so no caller can take it for a refusal.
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
        logger.debug("Starting pipeline execution: {}", pipeline.getName());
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
                        logger.debug("Pipeline stopped due to task failure: {}", task.getName());
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            // Not a task's failure: there is no failed task result to carry it, so it is thrown.
            logger.debug("Pipeline {} failed outside its tasks {}: {}", pipeline.getName(), idsOf(context), e.toString());
            overallSuccess = false;
            failure = e;
            throw e;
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

        logger.debug("Pipeline execution completed: {}", pipelineResult);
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
                    logger.debug("Task {} skipped: {}", taskName, skipReason);
                    return TaskResult.skipped(taskName, skipReason);
                }
            }

            // Execute the task
            TaskResult result = task.execute(context);
            return result != null ? result : TaskResult.success(taskName);

        } catch (Exception e) {
            // Which task it was. The command's one line, with the stack trace, is its caller's (SPEC-0141).
            logger.debug("Task {} failed {}: {}", taskName, idsOf(context), e.toString());
            return TaskResult.failed(taskName, e);
        }
    }

    /** The context's ids (order, correlation), sorted, for a log line. */
    private static String idsOf(TaskContext context) {
        return new TreeMap<>(context.highCardinalityObservationKeys()).toString();
    }
}
