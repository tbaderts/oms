package org.example.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.example.streaming.service.EventStreamProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;

/** SPEC-0119: with Kafka switched off the service starts only if something else provides the streams. */
class KafkaRequiredStartupTest {

    /** Command-line arguments, which outrank application.yml (builder properties are only defaults). */
    private static final String[] ARGS = {
        "--streaming.kafka.enabled=false", "--server.port=0", "--spring.rsocket.server.port=0"
    };

    private static SpringApplicationBuilder app() {
        return new SpringApplicationBuilder(StreamingServiceApplication.class);
    }

    @Test
    void refusesToStartWithoutKafkaOrAProvider() {
        assertThatThrownBy(() -> app().run(ARGS).close())
                .satisfies(e -> {
                    Throwable root = NestedExceptionUtils.getRootCause(e);
                    assertThat(root).isInstanceOf(IllegalStateException.class);
                    assertThat(root.getMessage())
                            .contains("KAFKA_ENABLED", "needs Kafka", "no mock mode", "KAFKA_ENABLED=true");
                    for (Throwable t = e; t != null; t = t.getCause()) {
                        assertThat(t).isNotInstanceOf(NoSuchBeanDefinitionException.class);
                    }
                });
    }

    @Test
    void startsWithTheSwitchOffWhenAProviderIsSupplied() {
        EventStreamProvider provider = mock(EventStreamProvider.class);
        try (ConfigurableApplicationContext context = app()
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("testEventStreamProvider", provider))
                .run(ARGS)) {
            assertThat(context.getBean(EventStreamProvider.class)).isSameAs(provider);
        }
    }
}
