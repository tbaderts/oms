package org.example.oms.service.command;

import java.net.URI;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import org.apache.avro.specific.SpecificRecord;
import org.example.common.model.cmd.Command;
import org.example.oms.security.OmsRole;

/**
 * One command type oms-core handles, declared once in {@link CommandRegistrations} (SPEC-0106): its
 * command-API model, its Avro record and how the record maps to the model, the order it names, the
 * processor that handles it, the problem type of its REST refusal, the roles that may send it over
 * REST (SPEC-0098) and whether a refusal over Kafka is final or kept (SPEC-0135).
 *
 * <p>A final class with a builder rather than a record, so that a later attribute (SPEC-0098's
 * role) can be added without touching the existing declarations.
 *
 * @param <C> the command-API model
 * @param <R> the Avro record
 */
public final class CommandType<C extends Command, R extends SpecificRecord> {

    private final Class<C> model;
    private final Class<R> avro;
    private final Function<R, C> fromAvro;
    private final Function<C, String> orderId;
    private final CommandHandler<C> handler;
    private final URI refusalProblemType;
    private final Set<OmsRole> roles;
    private final RefusalPolicy refusal;

    private CommandType(Builder<C, R> builder) {
        this.model = Objects.requireNonNull(builder.model, "model");
        this.avro = Objects.requireNonNull(builder.avro, () -> "avro class of " + model.getSimpleName());
        this.fromAvro = Objects.requireNonNull(builder.fromAvro, () -> "fromAvro of " + model.getSimpleName());
        this.orderId = Objects.requireNonNull(builder.orderId, () -> "orderId of " + model.getSimpleName());
        this.handler = Objects.requireNonNull(builder.handler, () -> "handler of " + model.getSimpleName());
        this.refusalProblemType = builder.refusalProblemType;
        this.roles = Set.copyOf(Objects.requireNonNull(builder.roles, () -> "roles of " + model.getSimpleName()));
        this.refusal = Objects.requireNonNull(builder.refusal, () -> "refusal of " + model.getSimpleName());
    }

    /** Starts the declaration of the type whose model and Avro record are these classes. */
    public static <C extends Command, R extends SpecificRecord> Builder<C, R> of(Class<C> model, Class<R> avro) {
        return new Builder<>(model, avro);
    }

    public Class<C> model() {
        return model;
    }

    public Class<R> avro() {
        return avro;
    }

    /** The problem type a REST refusal of this type carries; null when it is answered as a 400 CommandResult. */
    public URI refusalProblemType() {
        return refusalProblemType;
    }

    /**
     * The roles that may send this type over the command API (SPEC-0098); a caller holding any one of
     * them may. Empty: no caller may send it over REST. Kafka and scheduler commands are not checked.
     */
    public Set<OmsRole> roles() {
        return roles;
    }

    /** What becomes of a refused command of this type that arrived over Kafka (SPEC-0135). */
    public RefusalPolicy refusal() {
        return refusal;
    }

    /** The type's name: the model's simple name, as in the API discriminator. */
    public String name() {
        return model.getSimpleName();
    }

    /** The record in the command API's model, without its header. */
    Command fromAvro(SpecificRecord record) {
        return fromAvro.apply(avro.cast(record));
    }

    /** The order the command names; null when it names none. */
    String orderIdOf(Command command) {
        return orderId.apply(model.cast(command));
    }

    /** Runs the type's processor. */
    CommandDispatch handle(Command command, CommandOrigin origin) {
        return handler.handle(model.cast(command), origin);
    }

    @Override
    public String toString() {
        return "CommandType[" + name() + "]";
    }

    /**
     * Builds one {@link CommandType}; every part but the refusal problem type is required, the roles
     * (SPEC-0098) and the refusal policy (SPEC-0135) included, so that no entry is declared without
     * deciding who may send it and what becomes of its refusal.
     */
    public static final class Builder<C extends Command, R extends SpecificRecord> {

        private final Class<C> model;
        private final Class<R> avro;
        private Function<R, C> fromAvro;
        private Function<C, String> orderId;
        private CommandHandler<C> handler;
        private URI refusalProblemType;
        private Set<OmsRole> roles;
        private RefusalPolicy refusal;

        private Builder(Class<C> model, Class<R> avro) {
            this.model = model;
            this.avro = avro;
        }

        public Builder<C, R> fromAvro(Function<R, C> fromAvro) {
            this.fromAvro = fromAvro;
            return this;
        }

        public Builder<C, R> orderId(Function<C, String> orderId) {
            this.orderId = orderId;
            return this;
        }

        public Builder<C, R> handler(CommandHandler<C> handler) {
            this.handler = handler;
            return this;
        }

        public Builder<C, R> refusalProblemType(URI refusalProblemType) {
            this.refusalProblemType = refusalProblemType;
            return this;
        }

        /** The roles that may send this type over REST; none means no caller may (SPEC-0098). */
        public Builder<C, R> roles(OmsRole... roles) {
            this.roles = roles.length == 0 ? EnumSet.noneOf(OmsRole.class) : EnumSet.copyOf(Set.of(roles));
            return this;
        }

        /** Whether a refusal over Kafka is the answer or is kept for an operator (SPEC-0135). */
        public Builder<C, R> refusal(RefusalPolicy refusal) {
            this.refusal = refusal;
            return this;
        }

        public CommandType<C, R> build() {
            return new CommandType<>(this);
        }
    }
}
