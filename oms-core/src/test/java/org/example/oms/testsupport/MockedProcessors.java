package org.example.oms.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

import org.example.common.orchestration.ConditionalTask;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskOrchestrator;
import org.example.common.orchestration.TaskResult;
import org.mockito.quality.Strictness;

/**
 * Builds a command processor through its one constructor with a mock for every dependency
 * (SPEC-0108, shared since SPEC-0134). Each task mock keeps its real name (the inline mock maker
 * keeps the real class), succeeds, and, if conditional, always runs. A test then makes one task
 * fail or refuse and sees what the processor does with it.
 */
public final class MockedProcessors {

    private MockedProcessors() {}

    /** A processor and the dependencies it was built with. */
    public record Built<P>(P processor, List<Object> dependencies) {

        /** The dependency of this type; fails when the processor has none. */
        public <D> D dependency(Class<D> type) {
            return dependencies.stream()
                    .filter(type::isInstance)
                    .map(type::cast)
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            processor.getClass().getSimpleName() + " has no " + type.getSimpleName()));
        }

        /** The processor's tasks, in constructor order. */
        @SuppressWarnings("rawtypes")
        public List<Task> tasks() {
            return dependencies.stream().filter(Task.class::isInstance).map(Task.class::cast).toList();
        }
    }

    /**
     * Every dependency mocked, the orchestrator included, except those {@code given}: a given
     * instance takes the place of the mock of its type. Give a real {@link TaskOrchestrator} to run
     * the processor's pipeline, or a real task to see the processor with that task's own behaviour.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <P> Built<P> build(Class<P> processorType, Object... given) {
        Constructor<?>[] constructors = processorType.getConstructors();
        if (constructors.length != 1) {
            throw new IllegalStateException(processorType + " must have one constructor, has " + constructors.length);
        }
        Constructor<?> constructor = constructors[0];
        Class<?>[] types = constructor.getParameterTypes();
        List<Object> dependencies = new ArrayList<>();
        for (Class<?> type : types) {
            Object real = java.util.Arrays.stream(given).filter(type::isInstance).findFirst().orElse(null);
            if (real != null) {
                dependencies.add(real);
                continue;
            }
            // Lenient: a test that stops the pipeline early never reaches the later tasks' stubs.
            Object dependency = mock(type, withSettings().strictness(Strictness.LENIENT));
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
            dependencies.add(dependency);
        }
        try {
            return new Built<>((P) constructor.newInstance(dependencies.toArray()), List.copyOf(dependencies));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
