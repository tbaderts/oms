package org.omslab.core.service.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;

import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.core.mapper.OrderMapper;
import org.omslab.core.service.execution.ExecutionCommandProcessor;
import org.omslab.core.service.execution.ExecutionLifecycleCommandProcessor;
import org.omslab.core.service.lifecycle.OrderLifecycleCommandProcessor;
import org.omslab.core.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.NestedExceptionUtils;

/** SPEC-0106 AC-5: a command type declared twice stops the application context from starting. */
class CommandRegistryStartupTest {

    private static List<CommandType<?, ?>> types() {
        return CommandRegistrations.types(
                mock(OrderCreateCommandProcessor.class), mock(ExecutionCommandProcessor.class),
                mock(OrderPlaceCommandProcessor.class), mock(OrderLifecycleCommandProcessor.class),
                mock(ExecutionLifecycleCommandProcessor.class), mock(OrderMapper.class));
    }

    // Not @Configuration: component scanning of the application must not pick these up.
    static class PlainRegistry {
        @Bean
        CommandRegistry commandRegistry() {
            return new CommandRegistry(types());
        }
    }

    // Not @Configuration: component scanning of the application must not pick these up.
    static class DuplicateEntry {
        @Bean
        CommandRegistry commandRegistry() {
            List<CommandType<?, ?>> types = new ArrayList<>(types());
            types.add(CommandType.of(OrderAcceptCmd.class, org.omslab.common.model.msg.OrderAcceptCmd.class)
                    .fromAvro(m -> new OrderAcceptCmd().orderId(m.getOrderId()))
                    .orderId(OrderAcceptCmd::getOrderId)
                    .handler((c, origin) -> null)
                    .roles()
                    .refusal(RefusalPolicy.KEPT)
                    .build());
            return new CommandRegistry(types);
        }
    }

    @Test
    void duplicateEntryFailsStartup() {
        new ApplicationContextRunner().withUserConfiguration(DuplicateEntry.class).run(context -> {
            assertThat(context.getStartupFailure()).isNotNull();
            assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("OrderAcceptCmd");
        });
        new ApplicationContextRunner().withUserConfiguration(PlainRegistry.class).run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBean(CommandRegistry.class).types()).hasSize(15);
        });
    }
}
