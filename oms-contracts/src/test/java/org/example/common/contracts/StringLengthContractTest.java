package org.example.common.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.example.common.model.cmd.Command;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import jakarta.validation.constraints.Size;

/**
 * SPEC-0150: every string of every command has a maximum length, so that a longer value is refused
 * at the boundary and never reaches a column. The generator writes a {@code maxLength} as
 * {@code @Size(max = …)} on the property's getter.
 */
class StringLengthContractTest {

    @Test
    void everyCommandStringHasAMaxLength() {
        List<String> unbounded = new ArrayList<>();
        Set<Class<?>> seen = new HashSet<>();
        for (JsonSubTypes.Type command : Command.class.getAnnotation(JsonSubTypes.class).value()) {
            walk(command.value(), unbounded, seen);
        }

        assertTrue(seen.contains(org.example.common.model.cmd.Order.class), "the create's order was looked at");
        assertTrue(seen.contains(org.example.common.model.cmd.Execution.class), "the fill's execution was looked at");
        assertEquals(List.of(), unbounded, "command strings without a maxLength in oms-cmd-api.yml");
    }

    private static void walk(Class<?> model, List<String> unbounded, Set<Class<?>> seen) {
        if (!seen.add(model)) {
            return;
        }
        for (Method getter : model.getMethods()) {
            if (!getter.getName().startsWith("get") || getter.getParameterCount() > 0
                    || Modifier.isStatic(getter.getModifiers()) || getter.getName().equals("getClass")) {
                continue;
            }
            Class<?> type = getter.getReturnType();
            if (type == String.class) {
                Size size = getter.getAnnotation(Size.class);
                if (size == null || size.max() == Integer.MAX_VALUE) {
                    unbounded.add(model.getSimpleName() + "." + getter.getName());
                }
            } else if (!type.isEnum() && type.getPackage() == Command.class.getPackage()) {
                walk(type, unbounded, seen);
            }
        }
    }
}
