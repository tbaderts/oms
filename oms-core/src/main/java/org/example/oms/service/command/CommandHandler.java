package org.example.oms.service.command;

import org.example.common.model.cmd.Command;

/**
 * Runs one command type's processor and turns its result into a {@link CommandDispatch}
 * (SPEC-0106). Declared once per type in {@link CommandRegistrations}.
 */
@FunctionalInterface
public interface CommandHandler<C extends Command> {

    CommandDispatch handle(C command, CommandOrigin origin);
}
