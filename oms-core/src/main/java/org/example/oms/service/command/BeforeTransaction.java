package org.example.oms.service.command;

import org.example.common.model.cmd.Command;

/**
 * Work the dispatcher does for a command before its transaction begins, and undoes after the
 * transaction and its command-log row (SPEC-0138). It is for calls that must not hold a database
 * connection while they wait, such as the price service's reference price of a MARKET order.
 *
 * <p>{@link #prepare} runs on the dispatching thread with no transaction; the returned scope is
 * closed on the same thread when the dispatch ends, whatever its outcome.
 */
@FunctionalInterface
public interface BeforeTransaction {

    Scope prepare(Command command);

    /** What a preparation leaves behind for the command's duration; closing it clears it. */
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** Nothing to prepare. */
    BeforeTransaction NONE = command -> () -> { };
}
