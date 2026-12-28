package org.omslab.common.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.State;

/**
 * SPEC-0183: the transitions on the knowledge base's Order Lifecycle page are those of a market order's
 * state machine. When this fails, the page and {@link OrderStateMachineConfig#product()} disagree: correct
 * the page, or change it in the ticket that changes the machine.
 */
class OrderLifecyclePageTest {

    private static final Path PAGE = Path.of("..", "oms-knowledge-base", "domain", "concepts", "order-lifecycle.md");

    /** Starts the page's one list of transitions that do not exist; it ends at the next blank line. */
    private static final String NOT_TRANSITIONS = "**Not transitions.**";

    private static final String STATE = "\\b("
            + Arrays.stream(State.values()).map(State::name).collect(Collectors.joining("|")) + ")\\b";
    private static final Pattern DIAGRAM_ARROW = Pattern.compile("^\\s*" + STATE + "\\s*-->\\s*" + STATE, Pattern.MULTILINE);
    private static final Pattern MATRIX_ROW = Pattern.compile("^\\|\\s*" + STATE + "\\s*\\|\\s*" + STATE + "\\s*\\|", Pattern.MULTILINE);
    /** The target is looked ahead at, so that a chain (A → B → C) gives each of its steps. */
    private static final Pattern ANY_ARROW = Pattern.compile(
            STATE + "(?:\\s*\\([^)|]*\\))?\\s*(?:→|-->|->)\\s*(?=" + STATE + ")");

    private static String page;

    @BeforeAll
    static void readPage() throws IOException {
        page = Files.readString(PAGE);
    }

    @Test
    void theDiagramShowsTheStateMachine() {
        assertEquals(List.of(), differences(transitions(DIAGRAM_ARROW, section("## 3. "))), "section 3 of " + PAGE);
    }

    @Test
    void theMatrixListsTheStateMachine() {
        assertEquals(List.of(), differences(transitions(MATRIX_ROW, section("## 6. "))), "section 6 of " + PAGE);
    }

    @Test
    void noOtherArrowOnThePageIsRefused() {
        assertTrue(page.contains(NOT_TRANSITIONS), "the list '" + NOT_TRANSITIONS + "' is on the page");

        Set<String> shown = transitions(ANY_ARROW, withoutNotTransitions(page));

        assertFalse(shown.isEmpty(), "the page shows transitions");
        assertEquals(List.of(), refused(shown), PAGE.toString());
    }

    @Test
    void aRefusedOrMissingTransitionIsNamed() {
        String diagram = machine().stream().filter(t -> !t.equals("UNACK → EXP"))
                .map(t -> "    " + t.replace("→", "-->") + ": why\n").collect(Collectors.joining())
                + "    NEW --> REJ: Validation Failed\n    LIVE --> LIVE: Partial Fill\n    [*] --> NEW\n";
        String matrix = machine().stream().filter(t -> !t.equals("UNACK → EXP"))
                .map(t -> "| " + t.replace("→", "|") + " | why |\n").collect(Collectors.joining())
                + "| NEW | REJ | why |\n";

        List<String> expected = List.of("refused: NEW → REJ", "missing: UNACK → EXP");
        assertEquals(expected, differences(transitions(DIAGRAM_ARROW, diagram)));
        assertEquals(expected, differences(transitions(MATRIX_ROW, matrix)));
        assertEquals(List.of("refused: UNACK → FILLED"),
                refused(transitions(ANY_ARROW, "NEW → UNACK → FILLED, then LIVE → LIVE (partial) → CXL")));
    }

    /** What {@code shown} has that the machine refuses, then what the machine allows that it lacks. */
    static List<String> differences(Set<String> shown) {
        List<String> differences = new ArrayList<>(refused(shown));
        machine().stream().filter(t -> !shown.contains(t)).map(t -> "missing: " + t).forEach(differences::add);
        return differences;
    }

    private static List<String> refused(Set<String> shown) {
        Set<String> allowed = machine();
        return shown.stream().filter(t -> !allowed.contains(t)).map(t -> "refused: " + t).toList();
    }

    private static Set<String> machine() {
        StateMachineConfig<State> product = OrderStateMachineConfig.product();
        Set<String> allowed = new TreeSet<>();
        for (State from : State.values()) {
            product.getValidTransitions(from).forEach(to -> allowed.add(from + " → " + to));
        }
        return allowed;
    }

    /** The transitions {@code pattern} finds; a partial fill (LIVE → LIVE) is none. */
    private static Set<String> transitions(Pattern pattern, String text) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            if (!matcher.group(1).equals(matcher.group(2))) {
                found.add(matcher.group(1) + " → " + matcher.group(2));
            }
        }
        return found;
    }

    private static String section(String heading) {
        int start = page.indexOf("\n" + heading);
        assertTrue(start >= 0, "a section '" + heading + "' in " + PAGE);
        int end = page.indexOf("\n## ", start + 1);
        return page.substring(start, end < 0 ? page.length() : end);
    }

    private static String withoutNotTransitions(String text) {
        int start = text.indexOf(NOT_TRANSITIONS);
        int end = text.indexOf("\n\n", start);
        return text.substring(0, start) + (end < 0 ? "" : text.substring(end));
    }
}
