package org.example.common.orchestration;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;

/**
 * Keeps every stopped observation's context, so a test can check names, nesting, key values and
 * errors without a tracer (SPEC-0082).
 */
final class RecordingObservationHandler implements ObservationHandler<Observation.Context> {

    private final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

    @Override
    public void onStop(Observation.Context context) {
        stopped.add(context);
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        return true;
    }

    List<Observation.Context> stopped() {
        return List.copyOf(stopped);
    }

    List<Observation.Context> named(String name) {
        return stopped.stream().filter(c -> name.equals(c.getName())).toList();
    }

    Observation.Context only(String name) {
        List<Observation.Context> matching = named(name);
        if (matching.size() != 1) {
            throw new AssertionError("expected one observation " + name + ", found " + matching.size());
        }
        return matching.getFirst();
    }

    static Optional<String> low(Observation.Context context, String key) {
        return Optional.ofNullable(context.getLowCardinalityKeyValue(key)).map(kv -> kv.getValue());
    }

    static Optional<String> high(Observation.Context context, String key) {
        return Optional.ofNullable(context.getHighCardinalityKeyValue(key)).map(kv -> kv.getValue());
    }
}
