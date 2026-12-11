package org.example.streaming.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Field;

import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

/** SPEC-0119: without a stream provider the controller explains that the service needs Kafka. */
class TradeBlotterControllerKafkaRequiredTest {

    @Test
    void noProviderFailsWithTheKafkaMessage() {
        var none = new DefaultListableBeanFactory().getBeanProvider(EventStreamProvider.class);

        assertThatThrownBy(() -> new TradeBlotterController(none, "oms_accounts"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(TradeBlotterController.NO_PROVIDER)
                .hasMessageContaining("KAFKA_ENABLED")
                .hasMessageContaining("needs Kafka")
                .hasMessageContaining("no mock mode")
                .hasMessageContaining("KAFKA_ENABLED=true");
    }

    @Test
    void aProviderIsUsedAsIs() throws Exception {
        EventStreamProvider provider = mock(EventStreamProvider.class);
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("provider", provider);

        TradeBlotterController controller = new TradeBlotterController(factory.getBeanProvider(EventStreamProvider.class), "oms_accounts");

        Field field = TradeBlotterController.class.getDeclaredField("eventStreamProvider");
        field.setAccessible(true);
        assertThat(field.get(controller)).isSameAs(provider);
    }
}
