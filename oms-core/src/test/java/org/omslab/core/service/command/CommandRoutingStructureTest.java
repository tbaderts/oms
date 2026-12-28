package org.omslab.core.service.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0106 AC-7: the entry classes ask the registry and list no command types themselves, and the
 * lifecycle processors no longer publish their own type lists. SPEC-0109 may turn this into an
 * ArchUnit rule.
 */
class CommandRoutingStructureTest {

    private static final Path MAIN = Path.of("src/main/java/org/omslab/core");
    private static final List<Path> ENTRY_CLASSES = List.of(
            MAIN.resolve("config/CommandListener.java"),
            MAIN.resolve("service/command/CommandDispatcher.java"),
            MAIN.resolve("api/CommandController.java"));

    private static final Pattern TYPE_SWITCH = Pattern.compile("\\b(case|instanceof)\\s+\\w*Cmd\\b");
    private static final Pattern QUALIFIED = Pattern.compile("\\borg\\.omslab\\.(common\\.model|core)\\.");

    @Test
    void entryClassesHaveNoTypeSwitchesOrQualifiedNames() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : ENTRY_CLASSES) {
            assertTrue(Files.exists(file), "missing " + file.toAbsolutePath());
            String[] lines = stripComments(Files.readString(file)).split("\\R");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].strip();
                if (line.startsWith("package ") || line.startsWith("import ")) {
                    continue;
                }
                for (Pattern pattern : List.of(TYPE_SWITCH, QUALIFIED)) {
                    Matcher m = pattern.matcher(line);
                    if (m.find()) {
                        violations.add(file.getFileName() + ":" + (i + 1) + ": " + line);
                    }
                }
            }
        }
        assertEquals(List.of(), violations, "type switches or qualified names in the command entry classes");
    }

    /** SPEC-0180: a renamed package must not leave the pattern matching nothing. */
    @Test
    void theQualifiedNamePatternMatchesTheRealPackages() {
        for (Class<?> type : List.of(CommandDispatcher.class, org.omslab.common.model.msg.OrderCreateCmd.class,
                org.omslab.common.model.cmd.OrderCreateCmd.class)) {
            assertTrue(QUALIFIED.matcher(type.getName()).find(), type.getName());
        }
    }

    @Test
    void lifecycleProcessorsHaveNoStaticSupportsOrOrderIdOf() {
        for (Class<?> processor : List.of(OrderLifecycleCommandProcessor.class, ExecutionLifecycleCommandProcessor.class)) {
            List<String> statics = Arrays.stream(processor.getDeclaredMethods())
                    .filter(m -> Modifier.isStatic(m.getModifiers()))
                    .map(Method::getName)
                    .filter(name -> name.equals("supports") || name.equals("orderIdOf"))
                    .toList();
            assertEquals(List.of(), statics, processor.getSimpleName());
        }
    }

    /** The source without comments; line breaks kept, so line numbers still match. */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        boolean inString = false;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < source.length()) {
                    out.append(source.charAt(++i));
                } else if (c == '"') {
                    inString = false;
                }
                i++;
            } else if (c == '"') {
                inString = true;
                out.append(c);
                i++;
            } else if (source.startsWith("//", i)) {
                while (i < source.length() && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? source.length() : end + 2;
                source.substring(i, end).chars().filter(ch -> ch == '\n').forEach(ch -> out.append('\n'));
                i = end;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
