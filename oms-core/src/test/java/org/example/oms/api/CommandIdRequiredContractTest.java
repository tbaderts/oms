package org.example.oms.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.example.common.model.cmd.Command;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.yaml.snakeyaml.Yaml;

/**
 * SPEC-0145 AC-8: the generator writes no annotation for a required inherited property, so
 * {@link CommandIdRequiredValidator} checks it. It must ask for a commandId exactly where the
 * contract does.
 */
class CommandIdRequiredContractTest {

    @Test
    void theValidatorAgreesWithTheContract() throws Exception {
        Map<String, Object> schemas = map(map(contract().get("components")).get("schemas"));
        Map<String, Object> types = map(map(map(schemas.get("Command")).get("discriminator")).get("mapping"));
        assertThat(types).hasSize(15);

        CommandIdRequiredValidator validator = new CommandIdRequiredValidator();
        for (String type : types.keySet()) {
            Class<?> model = Class.forName("org.example.common.model.cmd." + type);
            assertThat(validator.supports(model)).as(type).isTrue();
            Command command = (Command) model.getDeclaredConstructor().newInstance();
            command.setType(type);
            BeanPropertyBindingResult errors = new BeanPropertyBindingResult(command, "command");
            validator.validate(command, errors);
            assertThat(errors.hasFieldErrors("commandId")).as(type).isEqualTo(requiresCommandId(schemas, type));

            command.setCommandId("C-1");
            BeanPropertyBindingResult withId = new BeanPropertyBindingResult(command, "command");
            validator.validate(command, withId);
            assertThat(withId.hasErrors()).as(type + " with an id").isFalse();
        }
    }

    private static boolean requiresCommandId(Map<String, Object> schemas, String type) {
        List<?> parts = (List<?>) map(schemas.get(type)).get("allOf");
        return parts.stream()
                .map(part -> (List<?>) map(part).get("required"))
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(Collectors.toSet())
                .contains("commandId");
    }

    private static Map<String, Object> contract() throws IOException {
        try (InputStream in = CommandIdRequiredContractTest.class
                .getResourceAsStream("/META-INF/oms-contracts/openapi/oms-cmd-api.yml")) {
            return new Yaml().load(in);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object node) {
        return (Map<String, Object>) node;
    }
}
