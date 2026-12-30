package org.omslab.core.integration;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Counts the statements Hibernate prepares (SPEC-0142) and their sequence calls, per sequence (SPEC-0047). Registered as the session
 * factory's statement inspector by the tests that measure the write set; it never changes the SQL.
 */
public class SqlCounter implements StatementInspector {

    private static final Pattern NEXTVAL = Pattern.compile("nextval\\s*\\(\\s*'([a-z_]+)'");
    private static final Map<String, AtomicLong> NEXTVALS = new ConcurrentHashMap<>();
    private static final Queue<String> STATEMENTS = new ConcurrentLinkedQueue<>();

    @Override
    public String inspect(String sql) {
        STATEMENTS.add(sql);
        Matcher matcher = NEXTVAL.matcher(normalized(sql));
        while (matcher.find()) {
            NEXTVALS.computeIfAbsent(matcher.group(1), k -> new AtomicLong()).incrementAndGet();
        }
        return sql;
    }

    private static String normalized(String sql) {
        return sql.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    public static void reset() {
        NEXTVALS.clear();
        STATEMENTS.clear();
    }

    /**
     * Statements prepared since the last reset whose whole SQL, in lower case and with single spaces,
     * matches.
     */
    public static long statements(String regex) {
        Pattern pattern = Pattern.compile(regex);
        return STATEMENTS.stream().filter(sql -> pattern.matcher(normalized(sql)).matches()).count();
    }

    /** The statements prepared since the last reset, exactly as Hibernate sent them. */
    public static List<String> recorded() {
        return List.copyOf(STATEMENTS);
    }

    /** Sequence calls prepared for this sequence since the last reset. */
    public static long nextvals(String sequence) {
        AtomicLong count = NEXTVALS.get(sequence);
        return count == null ? 0 : count.get();
    }

    /** Sequence calls prepared for any sequence since the last reset. */
    public static long nextvals() {
        return NEXTVALS.values().stream().mapToLong(AtomicLong::get).sum();
    }
}
