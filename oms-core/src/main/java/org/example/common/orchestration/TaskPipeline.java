package org.example.common.orchestration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import lombok.Getter;

/**
 * A named sequence of tasks. Tasks run in the order they were added: the declaration is the only
 * source of order (SPEC-0108). A declaration must list at least one task, no {@code null} task and
 * no task twice; {@link #build()}, {@link #of} and the orchestrator refuse one that does not
 * ({@link #validate()}).
 *
 * @param <T> the type of TaskContext used by tasks in this pipeline
 * @see <a href="file:///oms-knowledge-base/domain/concepts/execution-reporting.md">Execution Reporting - Task Pipeline Pattern</a>
 */
@Getter
public class TaskPipeline<T extends TaskContext> {

    private final String name;
    private final List<Task<T>> tasks;
    private boolean stopOnFailure;

    private TaskPipeline(String name) {
        this.name = name;
        this.tasks = new ArrayList<>();
        this.stopOnFailure = true;
    }

    /**
     * Creates a new pipeline builder.
     *
     * @param name the pipeline name
     * @param <T> the type of TaskContext
     * @return a new pipeline builder
     */
    public static <T extends TaskContext> Builder<T> builder(String name) {
        return new Builder<>(name);
    }

    /**
     * Creates a new named pipeline.
     *
     * @param name the pipeline name
     * @param <T> the type of TaskContext
     * @return a new pipeline
     */
    public static <T extends TaskContext> TaskPipeline<T> create(String name) {
        return new TaskPipeline<>(name);
    }

    /**
     * Declares a pipeline: its tasks run in exactly the order given, and it stops on the first
     * failure. The declaration is checked as by {@link #validate()}.
     *
     * @param name the pipeline name
     * @param tasks the tasks, in the order they run
     * @param <T> the type of TaskContext
     * @return the pipeline, ready to run
     * @throws IllegalArgumentException if the declaration is empty, has a {@code null} task or
     *     lists a task twice
     */
    @SafeVarargs
    public static <T extends TaskContext> TaskPipeline<T> of(String name, Task<T>... tasks) {
        return TaskPipeline.<T>create(name).addTasks(tasks).build();
    }

    /**
     * Adds a task to the pipeline.
     *
     * @param task the task to add
     * @return this pipeline for method chaining
     */
    public TaskPipeline<T> addTask(Task<T> task) {
        this.tasks.add(task);
        return this;
    }

    /**
     * Adds multiple tasks to the pipeline.
     *
     * @param tasks the tasks to add
     * @return this pipeline for method chaining
     */
    @SafeVarargs
    public final TaskPipeline<T> addTasks(Task<T>... tasks) {
        this.tasks.addAll(Arrays.asList(tasks));
        return this;
    }

    /**
     * Adds multiple tasks to the pipeline.
     *
     * @param tasks the tasks to add
     * @return this pipeline for method chaining
     */
    public TaskPipeline<T> addTasks(List<Task<T>> tasks) {
        this.tasks.addAll(tasks);
        return this;
    }

    /**
     * Configures whether the pipeline should stop on the first task failure.
     *
     * @param stopOnFailure true to stop on failure, false to continue
     * @return this pipeline for method chaining
     */
    public TaskPipeline<T> stopOnFailure(boolean stopOnFailure) {
        this.stopOnFailure = stopOnFailure;
        return this;
    }

    /**
     * Finalizes the pipeline: its tasks run in the order they were added.
     *
     * @return this pipeline ready for execution
     * @throws IllegalArgumentException if the declaration is malformed ({@link #validate()})
     */
    public TaskPipeline<T> build() {
        return validate();
    }

    /**
     * Checks that the declaration can run: at least one task, no {@code null} task and no task
     * twice. A task listed twice is the same instance twice (tasks are Spring singletons), so
     * duplicates are found by identity.
     *
     * @return this pipeline
     * @throws IllegalArgumentException naming the pipeline and the offending task when the
     *     declaration is malformed
     */
    public TaskPipeline<T> validate() {
        if (tasks.isEmpty()) {
            throw new IllegalArgumentException("Pipeline '" + name + "' declares no tasks");
        }
        Map<Task<T>, Integer> positions = new IdentityHashMap<>();
        for (int i = 0; i < tasks.size(); i++) {
            Task<T> task = tasks.get(i);
            int position = i + 1;
            if (task == null) {
                throw new IllegalArgumentException(
                        "Pipeline '" + name + "': task at position " + position + " is null");
            }
            Integer first = positions.putIfAbsent(task, position);
            if (first != null) {
                throw new IllegalArgumentException(String.format(
                        "Pipeline '%s' declares %s twice (positions %d and %d)",
                        name, nameOf(task), first, position));
            }
        }
        return this;
    }

    private static String nameOf(Task<?> task) {
        String name = task.getName();
        return name != null ? name : task.getClass().getSimpleName();
    }

    /**
     * Builder for creating task pipelines with a fluent API.
     *
     * @param <T> the type of TaskContext
     */
    public static class Builder<T extends TaskContext> {
        private final TaskPipeline<T> pipeline;

        private Builder(String name) {
            this.pipeline = new TaskPipeline<>(name);
        }

        public Builder<T> addTask(Task<T> task) {
            pipeline.addTask(task);
            return this;
        }

        @SafeVarargs
        public final Builder<T> addTasks(Task<T>... tasks) {
            pipeline.addTasks(tasks);
            return this;
        }

        public Builder<T> addTasks(List<Task<T>> tasks) {
            pipeline.addTasks(tasks);
            return this;
        }

        public Builder<T> stopOnFailure(boolean stopOnFailure) {
            pipeline.stopOnFailure(stopOnFailure);
            return this;
        }

        public TaskPipeline<T> build() {
            return pipeline.build();
        }
    }

    @Override
    public String toString() {
        return String.format(
                "TaskPipeline[name=%s, tasks=%d, stopOnFailure=%s]",
                name, tasks.size(), stopOnFailure);
    }
}
