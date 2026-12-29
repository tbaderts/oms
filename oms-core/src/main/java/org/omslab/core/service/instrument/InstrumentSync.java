package org.omslab.core.service.instrument;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.omslab.common.model.marketdata.Instrument;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Keeps the tradable instruments in step with the price service's listing (SPEC-0182).
 *
 * <p>Every {@code oms.instrument-sync.interval} (default one hour), on the scheduler leader only, it
 * compares the whole listing with the {@code instrument} table and, in one transaction,
 * <ul>
 *   <li>deactivates the active instruments that came from the listing ({@code listed}) and are no
 *       longer in it, and marks them with {@code delisted_at};</li>
 *   <li>reactivates those it deactivated itself and that are listed again, with the listing's name,
 *       since an exchange may give the symbol to another company;</li>
 *   <li>adds the symbols the table does not have.</li>
 * </ul>
 * An instrument that a changeset added or deactivated is left as it is.
 *
 * <p>A listing that would deactivate more than {@code oms.instrument-sync.max-deactivated-share} of the
 * active listed instruments, or that is empty, is refused as a whole: it is more likely broken than
 * true. So is one downloaded longer ago than {@code oms.instrument-sync.max-listing-age}: the price
 * service serves its last download for as long as it has no newer one. Whatever goes wrong, the table stays as it was and the next run tries again.
 *
 * <p>{@value #RUNS}{@code {outcome}} counts the runs. {@value #LISTING_AGE} is the age in seconds of
 * the listing applied last, and NaN on an instance that does not lead or has applied none.
 */
@Component
@Slf4j
public class InstrumentSync {

    static final String RUNS = "oms.instrument_sync.runs";
    static final String LISTING_AGE = "oms.instrument_sync.listing.age";

    /** Length of {@code instrument.symbol} and {@code instrument.name}. */
    private static final int MAX_LENGTH = 255;

    private static final String COUNTS = """
            with listing as (select unnest(?::text[]) as symbol)
            select count(*) as active, count(*) filter (where l.symbol is null) as missing
            from instrument i left join listing l on l.symbol = i.symbol
            where i.listed and i.active""";
    private static final String DEACTIVATE = """
            with listing as (select unnest(?::text[]) as symbol)
            update instrument i set active = false, delisted_at = now()
            where i.listed and i.active and not exists (select 1 from listing l where l.symbol = i.symbol)""";
    private static final String REACTIVATE = """
            update instrument i set active = true, delisted_at = null, name = l.name
            from unnest(?::text[], ?::text[]) as l(symbol, name)
            where l.symbol = i.symbol and i.delisted_at is not null""";
    private static final String ADD = """
            insert into instrument (symbol, name, active, listed)
            select l.symbol, l.name, true, true from unnest(?::text[], ?::text[]) as l(symbol, name)
            on conflict (symbol) do nothing""";

    /** How a run ended. */
    public enum Outcome {
        /** At least one instrument changed. */
        APPLIED,
        /** The table already agreed with the listing. */
        UNCHANGED,
        /** The price service has only its seed. */
        NO_LISTING,
        /** The price service gave no usable answer. */
        UNAVAILABLE,
        /** The listing is older than the maximum age. */
        STALE,
        /** The listing is empty or would deactivate too many instruments. */
        REFUSED,
        /** The database refused; nothing was changed. */
        FAILED
    }

    record Counts(int active, int missing) {}

    private final InstrumentListingClient client;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Leadership leadership;
    private final Clock clock;
    private final boolean enabled;
    private final BigDecimal maxDeactivatedShare;
    private final Duration maxListingAge;
    private final Map<Outcome, Counter> runs = new EnumMap<>(Outcome.class);
    /** When the listing applied last was downloaded; null before the first and on a follower. */
    private volatile Instant appliedListing;

    public InstrumentSync(
            InstrumentListingClient client,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            Leadership leadership,
            MeterRegistry meters,
            Clock clock,
            @Value("${oms.instrument-sync.enabled:true}") boolean enabled,
            @Value("${oms.instrument-sync.max-deactivated-share:0.10}") BigDecimal maxDeactivatedShare,
            @Value("${oms.instrument-sync.max-listing-age:P7D}") Duration maxListingAge) {
        if (maxDeactivatedShare.signum() < 0 || maxDeactivatedShare.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException(
                    "oms.instrument-sync.max-deactivated-share must be between 0 and 1: " + maxDeactivatedShare);
        }
        if (!maxListingAge.isPositive()) {
            throw new IllegalArgumentException("oms.instrument-sync.max-listing-age must be positive: " + maxListingAge);
        }
        this.client = client;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.leadership = leadership;
        this.clock = clock;
        this.enabled = enabled;
        this.maxDeactivatedShare = maxDeactivatedShare;
        this.maxListingAge = maxListingAge;
        for (Outcome outcome : Outcome.values()) {
            runs.put(outcome, Counter.builder(RUNS)
                    .description("Runs of the instrument sync by how they ended")
                    .tag("outcome", outcome.name())
                    .register(meters));
        }
        Gauge.builder(LISTING_AGE, this, InstrumentSync::listingAgeSeconds)
                .description("Age of the instrument listing applied last")
                .baseUnit("seconds")
                .register(meters);
    }

    @Scheduled(
            fixedDelayString = "${oms.instrument-sync.interval:PT1H}",
            initialDelayString = "${oms.instrument-sync.initial-delay:PT1M}")
    void scheduled() {
        if (!enabled) {
            return;
        }
        if (!leadership.holds(Role.SCHEDULER)) {
            appliedListing = null; // the new leader reports the age
            return;
        }
        run();
    }

    /** One run; never throws for a price service or database that fails. */
    public Outcome run() {
        Outcome outcome;
        try {
            outcome = sync();
        } catch (InstrumentListingUnavailableException e) {
            log.warn("[instrument-sync] no listing from the price service, instruments unchanged: {}", e.getMessage());
            outcome = Outcome.UNAVAILABLE;
        } catch (RuntimeException e) {
            log.error("[instrument-sync] failed, instruments unchanged: {}", e.toString(), e);
            outcome = Outcome.FAILED;
        }
        runs.get(outcome).increment();
        return outcome;
    }

    private Outcome sync() {
        Optional<InstrumentListing> fetched = client.fetch();
        if (fetched.isEmpty()) {
            log.info("[instrument-sync] the price service has not downloaded a listing yet, instruments unchanged");
            return Outcome.NO_LISTING;
        }
        InstrumentListing listing = fetched.get();
        if (listing.getDownloadedAt().toInstant().isBefore(clock.instant().minus(maxListingAge))) {
            log.warn("[instrument-sync] refused the listing of {}: it is older than {} (oms.instrument-sync.max-listing-age); "
                    + "instruments unchanged", listing.getDownloadedAt(), maxListingAge);
            return Outcome.STALE;
        }
        Map<String, String> names = namesBySymbol(listing.getInstruments());
        if (names.isEmpty()) {
            log.warn("[instrument-sync] refused an empty listing, instruments unchanged");
            return Outcome.REFUSED;
        }
        Outcome outcome = transaction.execute(status -> apply(names, listing));
        if (outcome != Outcome.REFUSED) {
            appliedListing = listing.getDownloadedAt().toInstant();
        }
        return outcome;
    }

    private Outcome apply(Map<String, String> names, InstrumentListing listing) {
        String[] symbols = names.keySet().toArray(String[]::new);
        String[] symbolNames = names.values().toArray(String[]::new);
        Counts counts = jdbc.query(statement(COUNTS, symbols), rs -> {
            rs.next();
            return new Counts(rs.getInt("active"), rs.getInt("missing"));
        });
        if (BigDecimal.valueOf(counts.missing()).compareTo(maxDeactivatedShare.multiply(BigDecimal.valueOf(counts.active()))) > 0) {
            log.warn("[instrument-sync] refused the listing of {}: it would deactivate {} of {} active listed instruments, "
                            + "more than the share {} (oms.instrument-sync.max-deactivated-share); instruments unchanged",
                    listing.getDownloadedAt(), counts.missing(), counts.active(), maxDeactivatedShare);
            return Outcome.REFUSED;
        }
        int deactivated = jdbc.update(statement(DEACTIVATE, symbols));
        int reactivated = jdbc.update(statement(REACTIVATE, symbols, symbolNames));
        int added = jdbc.update(statement(ADD, symbols, symbolNames));
        if (deactivated + reactivated + added == 0) {
            log.debug("[instrument-sync] listing of {}: nothing to change", listing.getDownloadedAt());
            return Outcome.UNCHANGED;
        }
        log.info("[instrument-sync] applied the listing of {}: {} added, {} deactivated, {} reactivated",
                listing.getDownloadedAt(), added, deactivated, reactivated);
        return Outcome.APPLIED;
    }

    /**
     * Symbols exactly as listed; those the table cannot hold (blank, overlong, with a NUL character) are
     * left out, and a repeated one keeps its first name.
     */
    private static Map<String, String> namesBySymbol(List<Instrument> instruments) {
        Map<String, String> names = new LinkedHashMap<>();
        for (Instrument instrument : instruments) {
            String symbol = instrument == null ? null : instrument.getSymbol();
            if (symbol == null || symbol.isBlank() || symbol.length() > MAX_LENGTH || symbol.indexOf('\0') >= 0
                    || names.containsKey(symbol)) {
                continue;
            }
            String name = instrument.getName() == null ? null : instrument.getName().replace("\0", "");
            names.put(symbol, name != null && name.length() > MAX_LENGTH ? name.substring(0, MAX_LENGTH) : name);
        }
        return names;
    }

    private static PreparedStatementCreator statement(String sql, String[]... arrays) {
        return connection -> {
            PreparedStatement statement = connection.prepareStatement(sql);
            for (int i = 0; i < arrays.length; i++) {
                Array array = connection.createArrayOf("text", arrays[i]);
                statement.setArray(i + 1, array);
            }
            return statement;
        };
    }

    private double listingAgeSeconds() {
        Instant applied = appliedListing;
        // A former leader would report until its next run. Not holds(): a metric must neither take the role nor do I/O.
        return applied == null || !leadership.heldAtLastCheck(Role.SCHEDULER) ? Double.NaN : Duration.between(applied, clock.instant()).toSeconds();
    }
}
