package org.example.oms.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskPipeline;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.util.ClassUtils;

/**
 * Guards what SPEC-0108 removed: a pipeline's declaration is the only source of its task order, so
 * no task carries an order value and no pipeline sorts; and every command processor returns the
 * one shared {@link ProcessorResult}. Plain reflection and Spring's classpath
 * scanner; SPEC-0109 may fold these into its architecture tests.
 */
class PipelineDeclarationGuardTest {

    @Test
    void taskDeclaresNoGetOrder() {
        assertEquals(List.of(), declaredNamed(Task.class, "getOrder"));
    }

    @Test
    void noTaskImplementationDeclaresGetOrder() {
        List<Class<?>> tasks = scan("org.example", new AssignableTypeFilter(Task.class));
        assertFalse(tasks.isEmpty(), "the scan found the tasks");

        List<String> offenders = tasks.stream()
                .filter(type -> Arrays.stream(type.getDeclaredMethods())
                        .anyMatch(m -> m.getName().equals("getOrder") && m.getParameterCount() == 0))
                .map(Class::getName)
                .toList();

        assertEquals(List.of(), offenders, "tasks that declare their own order");
    }

    @Test
    void taskPipelineHasNoSortByOrder() {
        assertEquals(List.of(), declaredNamed(TaskPipeline.class, "sortByOrder"));
        assertEquals(List.of(), declaredNamed(TaskPipeline.Builder.class, "sortByOrder"));
        assertFalse(Arrays.stream(TaskPipeline.class.getDeclaredFields()).anyMatch(f -> f.getName().equals("sortByOrder")),
                "TaskPipeline has a sortByOrder field");
    }

    @Test
    void processorsShareOneResultType() {
        List<Class<?>> processors = scan("org.example.oms.service", new RegexPatternTypeFilter(Pattern.compile(".*CommandProcessor")));
        assertEquals(5, processors.size(), () -> "the five command processors: " + processors);

        for (Class<?> processor : processors) {
            assertEquals(List.of(),
                    Arrays.stream(processor.getDeclaredClasses()).map(Class::getSimpleName).filter(n -> n.endsWith("Result")).toList(),
                    processor.getSimpleName() + " declares its own result class");
            List<Method> process = Arrays.stream(processor.getDeclaredMethods())
                    .filter(m -> m.getName().equals("process") && Modifier.isPublic(m.getModifiers()))
                    .toList();
            assertFalse(process.isEmpty(), processor.getSimpleName() + " has a public process method");
            for (Method method : process) {
                assertEquals(ProcessorResult.class, method.getReturnType(), method.toString());
            }
        }
        for (String removed : List.of(
                "org.example.oms.service.command.OrderCreateCommandProcessor$OrderCreateResult",
                "org.example.oms.service.place.OrderPlaceCommandProcessor$OrderPlaceResult",
                "org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor$OrderLifecycleResult",
                "org.example.oms.service.execution.ExecutionCommandProcessor$ExecutionProcessingResult",
                "org.example.oms.service.execution.ExecutionLifecycleCommandProcessor$ExecutionLifecycleResult")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(removed), removed + " still exists");
        }
    }

    static List<String> declaredNamed(Class<?> type, String name) {
        return Arrays.stream(type.getDeclaredMethods()).map(Method::getName).filter(name::equals).toList();
    }

    /** Every class under the package matching the filter, interfaces and abstract types included. */
    static List<Class<?>> scan(String basePackage, TypeFilter filter) {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter(filter);
        return scanner.findCandidateComponents(basePackage).stream()
                .map(definition -> ClassUtils.resolveClassName(definition.getBeanClassName(), PipelineDeclarationGuardTest.class.getClassLoader()))
                .distinct()
                .<Class<?>>map(type -> type)
                .toList();
    }
}
