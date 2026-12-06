package org.example.oms.service.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.apache.avro.Schema;
import org.apache.avro.specific.SpecificRecordBase;
import org.example.common.model.cmd.Command;
import org.example.oms.mapper.OrderMapper;
import org.example.oms.security.OmsRole;
import org.example.oms.service.execution.ExecutionCommandProcessor;
import org.example.oms.service.execution.ExecutionLifecycleCommandProcessor;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.example.oms.service.place.OrderPlaceCommandProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import com.fasterxml.jackson.annotation.JsonSubTypes;

/**
 * SPEC-0106 AC-4: every command type in the contracts has exactly one registry entry, checked in
 * both directions against the generated models and Avro records.
 */
class CommandRegistryCompletenessTest {

    private static final String AVRO_PACKAGE = "org.example.common.model.msg";
    private static final String COMMAND_HEADER = AVRO_PACKAGE + ".CommandHeader";
    /** Avro command records oms-core does not handle yet: they dead-letter over Kafka. */
    private static final Set<String> UNHANDLED = Set.of("QuoteCreateCmd", "QuoteRequestCreateCmd");

    private final CommandRegistry registry = new CommandRegistry(CommandRegistrations.types(
            mock(OrderCreateCommandProcessor.class), mock(ExecutionCommandProcessor.class),
            mock(OrderPlaceCommandProcessor.class), mock(OrderLifecycleCommandProcessor.class),
            mock(ExecutionLifecycleCommandProcessor.class), mock(OrderMapper.class)));

    @Test
    void everyDiscriminatorSubtypeHasAnEntry() {
        JsonSubTypes subTypes = Command.class.getAnnotation(JsonSubTypes.class);
        assertNotNull(subTypes, "Command carries the oms-cmd-api discriminator mapping");
        Set<String> contract = new TreeSet<>();
        for (JsonSubTypes.Type subType : subTypes.value()) {
            contract.add(subType.value().getName());
        }
        Set<String> registered = registry.types().stream()
                .map(type -> type.model().getName())
                .collect(Collectors.toCollection(TreeSet::new));

        assertEquals(Set.of(), difference(contract, registered),
                "command types in the oms-cmd-api discriminator mapping without a registry entry");
        assertEquals(Set.of(), difference(registered, contract),
                "registry entries whose model is not in the oms-cmd-api discriminator mapping");
    }

    @Test
    void everyAvroCommandRecordHasAnEntryExceptQuotes() throws ClassNotFoundException {
        Set<String> commandRecords = avroCommandRecords();
        assertTrue(commandRecords.size() >= 17,
                "the scan found only " + commandRecords.size() + " Avro command records: " + commandRecords);
        Set<String> registered = registry.types().stream()
                .map(type -> type.avro().getSimpleName())
                .collect(Collectors.toCollection(TreeSet::new));

        assertEquals(Set.of(), difference(difference(commandRecords, registered), UNHANDLED),
                "Avro command records without a registry entry");
        assertEquals(Set.of(), difference(registered, commandRecords),
                "registry entries whose Avro class is not a command record");
        assertEquals(UNHANDLED, difference(commandRecords, registered),
                "the unhandled command records are exactly the quotes");
    }

    @Test
    void everyEntryHasAModelAndAnAvroClass() {
        assertEquals(15, registry.types().size());
        for (CommandType<?, ?> type : registry.types()) {
            assertNotNull(type.model(), type.toString());
            assertNotNull(type.avro(), type.toString());
            assertEquals(type.model().getSimpleName(), type.avro().getSimpleName(), "model and Avro record of " + type.name());
            assertEquals(AVRO_PACKAGE, type.avro().getPackageName(), type.name());
        }
    }

    /** SPEC-0098 AC-4: every entry declares who may send it over REST, and the sets are the approved table. */
    @Test
    void everyEntryDeclaresItsApprovedRoles() {
        Map<String, Set<OmsRole>> declared = new TreeMap<>();
        for (CommandType<?, ?> type : registry.types()) {
            assertNotNull(type.roles(), type.toString());
            declared.put(type.name(), type.roles());
        }
        assertEquals(new TreeMap<>(approvedRoles()), declared);
    }

    /** The approved role table of SPEC-0098 (proposal, "What Changes"), by command type. */
    static Map<String, Set<OmsRole>> approvedRoles() {
        Set<OmsRole> client = Set.of(OmsRole.CLIENT);
        Set<OmsRole> trader = Set.of(OmsRole.TRADER);
        Set<OmsRole> venue = Set.of(OmsRole.VENUE);
        Set<OmsRole> ops = Set.of(OmsRole.OPS);
        return Map.ofEntries(
                Map.entry("OrderCreateCmd", client),
                Map.entry("OrderCancelRequestCmd", client),
                Map.entry("OrderReplaceRequestCmd", client),
                Map.entry("OrderPlaceCmd", trader),
                Map.entry("OrderAcceptCmd", venue),
                Map.entry("OrderRejectCmd", venue),
                Map.entry("ExecutionCreateCmd", venue),
                Map.entry("OrderCancelCmd", venue),
                Map.entry("OrderCancelRejectCmd", venue),
                Map.entry("OrderReplaceCmd", venue),
                Map.entry("ExecutionBustCmd", ops),
                Map.entry("ExecutionWhackCmd", ops),
                Map.entry("ExecutionCorrectCmd", ops),
                Map.entry("OrderExpireCmd", ops),
                Map.entry("OrderCloseCmd", ops));
    }

    /** Every generated Avro record whose header field is the shared CommandHeader (SPEC-0025). */
    private static Set<String> avroCommandRecords() throws ClassNotFoundException {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(SpecificRecordBase.class));
        Set<String> records = new TreeSet<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(AVRO_PACKAGE)) {
            Class<?> type = Class.forName(candidate.getBeanClassName());
            Schema schema = schemaOf(type);
            Schema.Field header = schema.getField("header");
            if (header != null && COMMAND_HEADER.equals(header.schema().getFullName())) {
                records.add(type.getSimpleName());
            }
        }
        return records;
    }

    private static Schema schemaOf(Class<?> type) {
        try {
            return (Schema) type.getField("SCHEMA$").get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No SCHEMA$ on " + type.getName(), e);
        }
    }

    private static Set<String> difference(Set<String> a, Set<String> b) {
        Set<String> result = new TreeSet<>(a);
        result.removeAll(b);
        return result;
    }
}
