package org.example.oms.service.command;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.MDC;

/**
 * The ids every line logged during a command's dispatch carries (SPEC-0141): the command's type, its
 * commandId and correlationId when it has them, and the order. {@link CommandDispatcher} opens the
 * scope around the whole dispatch; nobody else sets these keys.
 */
public final class CommandMdc {

    static final String COMMAND_TYPE = "commandType";
    static final String COMMAND_ID = "commandId";
    static final String CORRELATION_ID = "correlationId";
    static final String ORDER_ID = "orderId";

    private static final List<String> KEYS = List.of(COMMAND_TYPE, COMMAND_ID, CORRELATION_ID, ORDER_ID);

    private static final Pattern LINE_BREAKS = Pattern.compile("\\s*\\R\\s*");

    private CommandMdc() {}

    /**
     * Puts the ids in the MDC until the scope is closed. A null id is absent, also when an enclosing
     * scope has one: it is another command's.
     */
    static Scope open(String commandType, String commandId, String correlationId, String orderId) {
        Map<String, String> before = new HashMap<>();
        KEYS.forEach(key -> before.put(key, MDC.get(key)));
        set(COMMAND_TYPE, commandType);
        set(COMMAND_ID, commandId);
        set(CORRELATION_ID, correlationId);
        set(ORDER_ID, orderId);
        return () -> before.forEach(CommandMdc::set);
    }

    /**
     * Names the order once it is known: a create's, when its id is assigned. Does nothing outside a
     * dispatch, where no scope would take the id away again.
     */
    public static void orderId(String orderId) {
        if (MDC.get(COMMAND_TYPE) != null) {
            set(ORDER_ID, orderId);
        }
    }

    /** The text with each line break, and the space around it, as one space. */
    static String oneLine(String text) {
        return LINE_BREAKS.matcher(text).replaceAll(" ");
    }

    private static void set(String key, String value) {
        if (value != null) {
            // Printed in every console line, and a client chooses its ids.
            MDC.put(key, oneLine(value));
        } else {
            MDC.remove(key);
        }
    }

    /** Puts back the values that were there before {@link #open}. */
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
