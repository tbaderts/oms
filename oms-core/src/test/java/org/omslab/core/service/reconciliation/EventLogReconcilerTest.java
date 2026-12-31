package org.omslab.core.service.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.OrderReplayService;
import org.omslab.core.service.command.NoTransactions;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.omslab.core.service.reconciliation.EventLogCoverageCheck.Coverage;
import org.omslab.core.service.reconciliation.EventLogCoverageCheck.Finding;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0147: when the reconciler runs, and what its gauges say. The checks run against a database elsewhere. */
class EventLogReconcilerTest {

    private static final Coverage FOUND = new Coverage(5, List.of(
            new Finding("O-1", 4L, 3, 1, 3), // version ahead of the keys
            new Finding("O-2", 4L, 4, 1, 3)), null); // a version missing

    private final OrderRepository orders = mock(OrderRepository.class);
    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final OrderReplayService replay = mock(OrderReplayService.class);
    private final Leadership leadership = mock(Leadership.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final EventLogCoverageCheck coverage = mock(EventLogCoverageCheck.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final EventLogReconciler reconciler = new EventLogReconciler(orders, executions, replay, leadership, jdbc,
            NoTransactions.manager(), registry, coverage, true, 50, 10, 20);

    /** AC-7: an instance that found something and lost the leadership must not keep the alert firing. */
    @Test
    void withoutLeadershipItRunsNothingAndReportsZero() {
        when(leadership.holds(Role.SCHEDULER)).thenReturn(true, false);
        when(coverage.run()).thenReturn(FOUND);
        reconciler.scheduled();
        assertThat(gauge("oms.event_log.inconsistent")).isEqualTo(1.0);
        assertThat(gauge("oms.event_log.gaps")).isEqualTo(1.0);
        org.mockito.Mockito.clearInvocations(jdbc, coverage);

        reconciler.scheduled();

        assertThat(gauge("oms.event_log.inconsistent")).isZero();
        assertThat(gauge("oms.event_log.gaps")).isZero();
        verify(coverage, never()).run();
        verify(coverage).reset();
        verifyNoInteractions(jdbc, orders, executions, replay);
    }

    /** The check has moved on by then, so its findings would not come back. */
    @Test
    void findingsAreReportedEvenWhenTheSampleFails() {
        when(leadership.holds(Role.SCHEDULER)).thenReturn(true);
        when(coverage.run()).thenReturn(FOUND);
        when(jdbc.queryForList(anyString(), org.mockito.ArgumentMatchers.<Class<String>>any(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("down"));

        reconciler.scheduled();

        assertThat(gauge("oms.event_log.inconsistent")).isEqualTo(1.0);
        assertThat(gauge("oms.event_log.gaps")).isEqualTo(1.0);
        assertThat(registry.get("oms.event_log.covered").counter().count()).isEqualTo(5.0);
    }

    /** A slice that fails on every run must hide neither what was found before it nor the sample. */
    @Test
    void aFailedCheckIsReportedWithItsFindingsAndClearsNothing() {
        when(leadership.holds(Role.SCHEDULER)).thenReturn(true);
        var failure = new DataAccessResourceFailureException("slice");
        when(coverage.run()).thenReturn(new EventLogCoverageCheck.Coverage(5, FOUND.findings(), failure),
                new EventLogCoverageCheck.Coverage(0, java.util.List.of(), failure));

        org.assertj.core.api.Assertions.assertThatThrownBy(reconciler::reconcile).isSameAs(failure);
        assertThat(gauge("oms.event_log.inconsistent")).isEqualTo(1.0);
        verify(jdbc, org.mockito.Mockito.times(2))
                .queryForList(anyString(), org.mockito.ArgumentMatchers.<Class<String>>any(), any(Object[].class));

        reconciler.scheduled();
        assertThat(gauge("oms.event_log.inconsistent")).as("nothing was checked, so nothing is cleared").isEqualTo(1.0);
        assertThat(gauge("oms.event_log.gaps")).isEqualTo(1.0);
    }

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }
}
