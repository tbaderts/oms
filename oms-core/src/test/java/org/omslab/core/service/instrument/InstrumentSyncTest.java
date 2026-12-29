package org.omslab.core.service.instrument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.common.model.marketdata.Instrument;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.PlatformTransactionManager;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0182 AC-8 and the settings: who runs the sync. What it does is InstrumentSyncIntegrationTest's. */
class InstrumentSyncTest {

    private final InstrumentListingClient client = mock(InstrumentListingClient.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Leadership leadership = mock(Leadership.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private InstrumentSync sync(boolean enabled, String share) {
        return sync(enabled, share, Duration.ofDays(7));
    }

    private InstrumentSync sync(boolean enabled, String share, Duration maxListingAge) {
        return new InstrumentSync(client, jdbc, mock(PlatformTransactionManager.class), leadership, meters,
                Clock.systemUTC(), enabled, new BigDecimal(share), maxListingAge);
    }

    @Test
    void onlyTheLeaderRuns() {
        InstrumentSync sync = sync(true, "0.10");
        when(client.fetch()).thenReturn(Optional.empty());

        when(leadership.holds(Role.SCHEDULER)).thenReturn(false);
        sync.scheduled();
        verifyNoInteractions(client, jdbc);

        when(leadership.holds(Role.SCHEDULER)).thenReturn(true);
        sync.scheduled();
        verify(client).fetch();
        assertEquals(1, meters.get(InstrumentSync.RUNS).tag("outcome", "NO_LISTING").counter().count());
        assertTrue(Double.isNaN(meters.get(InstrumentSync.LISTING_AGE).gauge().value()), "no listing applied, no age");
    }

    /** The age is the leader's to report: an instance that lost the role stops at once, not at its next run. */
    @Test
    void aFormerLeaderReportsNoAge() {
        InstrumentSync sync = sync(true, "0.10");
        when(leadership.holds(Role.SCHEDULER)).thenReturn(true);
        when(client.fetch()).thenReturn(Optional.of(InstrumentListing.builder().downloadedAt(OffsetDateTime.now().minusHours(1))
                .instruments(List.of(Instrument.builder().symbol("F").build())).build()));
        when(jdbc.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenReturn(new InstrumentSync.Counts(1, 0));
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        sync.scheduled();
        assertEquals(3600, meters.get(InstrumentSync.LISTING_AGE).gauge().value(), 60);

        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(false);

        assertTrue(Double.isNaN(meters.get(InstrumentSync.LISTING_AGE).gauge().value()));
        verify(leadership).holds(Role.SCHEDULER); // by the run only: a metric must not take the role
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-P1D"})
    void maximumAgeMustBePositive(String age) {
        assertThrows(IllegalArgumentException.class, () -> sync(true, "0.10", Duration.parse(age)));
    }

    @Test
    void switchedOffDoesNothing() {
        when(leadership.holds(any())).thenReturn(true);
        sync(false, "0.10").scheduled();
        verifyNoInteractions(client, jdbc, leadership);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "1.01", "10"})
    void shareOutsideZeroToOneIsRefusedAtStart(String share) {
        assertThrows(IllegalArgumentException.class, () -> sync(true, share));
    }
}
