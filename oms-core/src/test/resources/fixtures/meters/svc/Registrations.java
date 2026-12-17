// SPEC-0133: fixture for SourceMetersTest. Not compiled; read as text only.
package fixture;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.annotation.Observed;

class Registrations {

    static final String CONSTANT_NAME = "oms.fixture.constant";
    static final String PREFIX = "oms.fixture.";

    void register(MeterRegistry registry) {
        Counter.builder("oms.fixture.builder").tag("oms.fixture_tag", "x").register(registry);
        registry.gauge(
                "oms.fixture.multi-line", registry, r -> 1);
        registry.counter("oms.fixture.shorthand", "reason", "oms.fixture.tag-value").increment();
        counter(registry, "simulator.fixture.helper");
        Counter.builder(PREFIX + "dynamic").register(registry);
        Counter.builder("kafka.dead.letters.fixture").register(registry);
        Counter.builder("other.not.ours").register(registry);
    }

    private static Counter counter(MeterRegistry registry, String name) {
        return Counter.builder(name).register(registry);
    }


    @Observed(name = "oms.fixture-observed.process")
    void observed() {
    }

    @Timed("oms.fixture.timed")
    void timed() {
    }
}
