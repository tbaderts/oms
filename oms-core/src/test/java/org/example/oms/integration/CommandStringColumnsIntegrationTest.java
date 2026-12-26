package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0150 AC-7: no string of a command may be longer than a column it is stored in. The lengths are
 * read from the migrated database, because the column is what refuses a value.
 */
class CommandStringColumnsIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    void noLimitIsAboveItsColumn() {
        assertThat(CommandStringColumns.drift(CommandStringColumns.limits(), lengths())).isEmpty();
    }

    /** A new column of these tables must be named too: either a command string fills it, or it is known not to. */
    @Test
    void everyTextColumnIsAccountedFor() {
        Set<String> named = new TreeSet<>(CommandStringColumns.OTHER_COLUMNS);
        CommandStringColumns.COLUMNS.values().forEach(named::addAll);

        assertThat(new TreeSet<>(lengths().keySet().stream()
                .filter(column -> CommandStringColumns.TABLES.contains(column.substring(0, column.indexOf('.'))))
                .toList())).isEqualTo(named);
    }

    private Map<String, Integer> lengths() {
        Map<String, Integer> lengths = new HashMap<>();
        jdbc.query("""
                select table_name, column_name, character_maximum_length from information_schema.columns
                where table_schema = 'public' and character_maximum_length is not null
                """, row -> {
            lengths.put(row.getString(1) + "." + row.getString(2), row.getInt(3));
        });
        return lengths;
    }
}
