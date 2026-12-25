package org.example.oms.api;

import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.OrderCreateCmd;
import org.springframework.util.StringUtils;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

/**
 * Every command sent over REST carries a {@code commandId}, except a create, which its session and
 * client order id identify (SPEC-0145). The contract says so, but the generator writes no annotation
 * for a required property the command inherits, so bean validation does not see it.
 */
final class CommandIdRequiredValidator implements Validator {

    @Override
    public boolean supports(Class<?> type) {
        return Command.class.isAssignableFrom(type);
    }

    @Override
    public void validate(Object target, Errors errors) {
        Command command = (Command) target;
        if (!(command instanceof OrderCreateCmd) && !StringUtils.hasText(command.getCommandId())) {
            errors.rejectValue("commandId", "NotBlank", "must not be blank");
        }
    }
}
