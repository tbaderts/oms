package org.example.oms.service.command;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.avro.specific.SpecificRecord;
import org.example.common.model.cmd.Command;

/**
 * The command types oms-core handles, one entry each (SPEC-0106). The listener, the dispatcher and
 * the command API ask it instead of listing the types themselves. The entries are declared in
 * {@link CommandRegistrations}.
 *
 * <p>Lookups are by exact class: generated models and Avro records are leaf classes, and anything
 * else is treated as unregistered (501 over REST, the dead-letter topic over Kafka).
 */
public class CommandRegistry {

    private final List<CommandType<?, ?>> types;
    private final Map<Class<?>, CommandType<?, ?>> byModel = new HashMap<>();
    private final Map<Class<?>, CommandType<?, ?>> byAvro = new HashMap<>();

    /** @throws IllegalStateException if two entries declare the same model or Avro class */
    public CommandRegistry(List<CommandType<?, ?>> types) {
        this.types = List.copyOf(types);
        for (CommandType<?, ?> type : this.types) {
            index(byModel, type.model(), type);
            index(byAvro, type.avro(), type);
        }
    }

    private static void index(Map<Class<?>, CommandType<?, ?>> index, Class<?> key, CommandType<?, ?> type) {
        if (index.putIfAbsent(key, type) != null) {
            throw new IllegalStateException("Duplicate command registry entry for " + key.getSimpleName());
        }
    }

    /** The entry of the command's type; empty for null or an unregistered type. */
    public Optional<CommandType<?, ?>> find(Command command) {
        return command == null ? Optional.empty() : Optional.ofNullable(byModel.get(command.getClass()));
    }

    /**
     * The command a record carries, in the command API's model, without its header.
     *
     * @throws IllegalArgumentException for a record of an unregistered type: a contract problem, not
     *     a transient fault, so over Kafka it goes to the dead-letter topic with its original bytes
     */
    public Command fromAvro(SpecificRecord record) {
        CommandType<?, ?> type = byAvro.get(record.getClass());
        if (type == null) {
            throw new IllegalArgumentException("Unsupported command type: " + record.getClass().getName());
        }
        return type.fromAvro(record);
    }

    /** The order a command names, before any processor ran; null for a create, which has none yet. */
    public String orderIdOf(Command command) {
        return find(command).map(type -> type.orderIdOf(command)).orElse(null);
    }

    /** The problem type a REST refusal of this command carries, if its type declares one. */
    public Optional<URI> refusalProblemType(Command command) {
        return find(command).map(CommandType::refusalProblemType);
    }

    /**
     * Whether a refusal of this command over Kafka is kept for an operator (SPEC-0135): its type
     * reports a fact of the venue. False for an unregistered type.
     */
    public boolean keepsRefusal(Command command) {
        return find(command).map(type -> type.refusal() == RefusalPolicy.KEPT).orElse(false);
    }

    /** Every entry, in declaration order. */
    public Collection<CommandType<?, ?>> types() {
        return Collections.unmodifiableList(types);
    }
}
