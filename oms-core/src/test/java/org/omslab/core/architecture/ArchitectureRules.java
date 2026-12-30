package org.omslab.core.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.omslab.common.api.ExecuteApi;
import org.omslab.common.api.RedriveApi;
import org.omslab.common.api.ExecutionsApi;
import org.omslab.common.api.OrdersApi;
import org.omslab.common.api.SearchApi;
import org.omslab.common.model.Order;
import org.omslab.common.orchestration.Task;
import org.omslab.core.kafka.CommandRedriveSender;
import org.omslab.core.kafka.errors.DeadLetterSender;
import org.omslab.core.mapper.OutboxRecordMapper;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.MessagePublisher;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.OutboxPayloads;
import org.omslab.core.service.tree.PendingRequestResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.core.support.DefaultRepositoryMetadata;
import org.springframework.data.repository.query.parser.PartTree;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import jakarta.persistence.EntityManager;

/**
 * SPEC-0109: the architecture policies of {@code specs/policies/architecture-policies.md} that the
 * build enforces, as ArchUnit rules over oms-core's production classes ({@link OmsCoreClasses}).
 *
 * <p>Every rule's description starts with its policy id, so a failure in {@code ./gradlew test} reads
 * "Rule 'P-NN …' was violated" followed by one line per violation naming the class. Each rule has a
 * fixture in {@code org.omslab.archfixtures} that proves it reports a violation.
 */
final class ArchitectureRules {

    private static final String SEE_POLICIES = "see specs/policies/architecture-policies.md";

    private ArchitectureRules() {
    }

    // ---------------------------------------------------------------------------------------------
    // Shared predicates
    // ---------------------------------------------------------------------------------------------

    /** The outermost enclosing class, so nested, anonymous and local classes are judged with their owner. */
    static JavaClass topLevel(JavaClass javaClass) {
        JavaClass current = javaClass;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current;
    }

    private static DescribedPredicate<JavaClass> topLevelIn(String description, DescribedPredicate<? super JavaClass> predicate) {
        return describe(description, javaClass -> predicate.test(topLevel(javaClass)));
    }

    private static DescribedPredicate<JavaClass> named(Class<?>... types) {
        Set<String> names = java.util.Arrays.stream(types).map(Class::getName).collect(java.util.stream.Collectors.toSet());
        return describe("one of " + names, javaClass -> names.contains(javaClass.getName()));
    }

    // ---------------------------------------------------------------------------------------------
    // P-06 Kafka only through the transactional outbox
    // ---------------------------------------------------------------------------------------------

    private static final Pattern KAFKA_CONFIG = Pattern.compile("Kafka.*Config");

    /**
     * The classes that may use a Kafka producer: the same intent as {@code R04}'s allow list in
     * {@code specs/policies/rules.json}. Nested classes are judged by their top-level class.
     *
     * <ul>
     *   <li>{@code OutboxRelay} and {@code MessagePublisher}: the outbox drain and the one publisher;</li>
     *   <li>the Kafka configuration: {@code Kafka*Config} in {@code org.omslab.core.config};</li>
     *   <li>the Kafka error-policy wiring, by name: {@code DeadLetterSender} and
     *       {@code ErrorPolicyConfig} in {@code org.omslab.core.kafka.errors}, {@code CommandBackOffs}
     *       and {@code OutboxDeadLetterPublisher}.</li>
     * </ul>
     *
     * <p><b>Adding a publishing path</b> (for example SPEC-0099's dead-letter redrive): a class that
     * must publish outside the outbox is a P-06 exception, decided in that ticket's design and approved
     * with it. It is then added here as one entry, with a comment giving the reason and the ticket id,
     * e.g. {@code "org.omslab.core.admin.SomeRedrivePublisher" // SPEC-0099: redrives a dead letter
     * as-is; the original publish already went through the outbox}. Never widen the patterns.
     */
    static final Set<String> KAFKA_ALLOWED_CLASSES = Set.of(
            "org.omslab.core.service.OutboxRelay",
            "org.omslab.core.service.MessagePublisher",
            "org.omslab.core.config.CommandBackOffs",
            "org.omslab.core.kafka.errors.DeadLetterSender",
            "org.omslab.core.kafka.errors.ErrorPolicyConfig",
            "org.omslab.core.service.OutboxDeadLetterPublisher",
            // SPEC-0099: synchronous command redrive to the command topic through CommandRedriveSender
            // (approved P-06 exception): a redrive writes nothing to the database, and the operator
            // needs the written partition and offset, or a 503 with nothing written.
            "org.omslab.core.admin.CommandRedriveService");

    static final DescribedPredicate<JavaClass> KAFKA_ALLOWED = topLevelIn(
            "allowed to use a Kafka producer (OutboxRelay, MessagePublisher, Kafka*Config, Kafka error-policy wiring)",
            describe("allowed", javaClass -> KAFKA_ALLOWED_CLASSES.contains(javaClass.getName())
                    || (javaClass.getPackageName().equals("org.omslab.core.config")
                            && KAFKA_CONFIG.matcher(javaClass.getSimpleName()).matches())));

    static final ArchRule KAFKA_ONLY_THROUGH_OUTBOX = noClasses().that(not(KAFKA_ALLOWED))
            .should().dependOnClassesThat(assignableTo(KafkaOperations.class)
                    .or(assignableTo(org.apache.kafka.clients.producer.Producer.class))
                    .or(assignableTo(MessagePublisher.class))
                    // DeadLetterSender publishes any ProducerRecord (MessagePublisher implements it)
                    .or(assignableTo(DeadLetterSender.class))
                    // CommandRedriveSender writes a redriven command (SPEC-0099); only its one user may
                    .or(assignableTo(CommandRedriveSender.class)))
            .as("P-06 Kafka only through the transactional outbox: only OutboxRelay, MessagePublisher, "
                    + "the Kafka configuration and the Kafka error-policy wiring may use a Kafka producer")
            .because("events reach Kafka through the outbox drained by OutboxRelay, " + SEE_POLICIES);

    // ---------------------------------------------------------------------------------------------
    // P-08 Concurrency and idempotency are explicit
    // ---------------------------------------------------------------------------------------------

    /** {@code OrderEvent e} or {@code order_events e}, with the alias when the query gives one. */
    private static final Pattern ORDER_EVENT_SOURCE =
            Pattern.compile("\\b(?:OrderEvent|order_events)\\b(?:\\s+as\\b)?(?:\\s+(\\w+))?", Pattern.CASE_INSENSITIVE);

    private static final Pattern SELECT_LIST =
            Pattern.compile("\\bselect\\b.*?\\bfrom\\b", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * Whether JPQL or SQL text compares, takes the min or max of, or orders by the id of an order event.
     * The id may only be selected: anywhere else it counts, also in a join. An unqualified {@code id}, or
     * {@code id(x)}, in a query that reads order events is taken for theirs, so qualify another table's id.
     *
     * <p>Not seen: a selected id that is sorted by its column alias, a {@code Sort} or {@code Pageable}
     * passed at run time, SQL outside repositories, and Java code that compares {@code OrderEvent#getId()}.
     * A select list is taken to end at the first {@code from}, so select the id before an {@code extract(… from …)}.
     */
    static boolean usesOrderEventIdAsOrder(String query) {
        String outsideSelectLists = SELECT_LIST.matcher(query).replaceAll(" from ");
        Matcher source = ORDER_EVENT_SOURCE.matcher(query);
        while (source.find()) {
            String qualifiers = "order_events" + (source.group(1) != null ? "|" + source.group(1) : "");
            String id = "(?:\\b(?:" + qualifiers + ")\\.id\\b|(?<![\\w.:])id\\b)";
            // In a select list the id may stand on its own, but not be compared, sorted by or aggregated.
            String misuse = id + "\\s*(?:[=<>]|!=|(?:not\\s+)?(?:in|between)\\b)"
                    + "|[=<>]\\s*" + id
                    + "|\\b(?:min|max)\\s*\\(\\s*" + id
                    + "|\\border\\s+by\\b(?:[^()]|\\([^()]*\\))*?" + id;
            if (Pattern.compile(id, Pattern.CASE_INSENSITIVE).matcher(outsideSelectLists).find()
                    || Pattern.compile(misuse, Pattern.CASE_INSENSITIVE).matcher(query).find()) {
                return true;
            }
        }
        return false;
    }

    /** Whether a derived query of a repository for order events has a condition on, or sorts by, the id. */
    private static boolean derivedFromOrderEventId(JavaMethod method) {
        if (!method.getModifiers().contains(JavaModifier.ABSTRACT)
                || new DefaultRepositoryMetadata(method.getOwner().reflect()).getDomainType() != OrderEvent.class) {
            return false;
        }
        PartTree tree = new PartTree(method.getName(), OrderEvent.class);
        return tree.getParts().stream().anyMatch(part -> part.getProperty().getSegment().equals("id"))
                || tree.getSort().getOrderFor("id") != null;
    }

    private static final ArchCondition<JavaMethod> USE_ORDER_EVENT_ID_AS_ORDER =
            new ArchCondition<>("compare or order by the id of an order event") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    boolean used = method.tryGetAnnotationOfType(Query.class)
                            .map(query -> usesOrderEventIdAsOrder(query.value()))
                            .orElseGet(() -> derivedFromOrderEventId(method));
                    events.add(new SimpleConditionEvent(method, used,
                            method.getFullName() + " compares or orders by the id of an order event"));
                }
            };

    static final ArchRule ORDER_EVENTS_NOT_ORDERED_BY_ID = noMethods()
            .that().areDeclaredInClassesThat().areAssignableTo(org.springframework.data.repository.Repository.class)
            .should(USE_ORDER_EVENT_ID_AS_ORDER)
            .as("P-08 Concurrency and idempotency are explicit: repository queries compare order events by "
                    + "version, never by id")
            .because("event ids do not follow commit order across instances (SPEC-0188), " + SEE_POLICIES);

    // ---------------------------------------------------------------------------------------------
    // P-09 Commands and queries stay separate
    // ---------------------------------------------------------------------------------------------

    /** The generated query API interfaces; their implementations are the query controllers. */
    static final List<Class<?>> QUERY_API_INTERFACES = List.of(SearchApi.class, OrdersApi.class, ExecutionsApi.class);

    /** The generated command API interfaces; a new one (e.g. from SPEC-0098) is added here. */
    static final List<Class<?>> COMMAND_API_INTERFACES = List.of(ExecuteApi.class, RedriveApi.class);

    static final DescribedPredicate<JavaClass> QUERY_SIDE = describe(
            "query side (implementations of " + QUERY_API_INTERFACES.stream().map(Class::getSimpleName).toList()
                    + ", *QueryService, *ReadService)",
            javaClass -> QUERY_API_INTERFACES.stream().anyMatch(javaClass::isAssignableTo)
                    || javaClass.getSimpleName().endsWith("QueryService")
                    || javaClass.getSimpleName().endsWith("ReadService"));

    static final DescribedPredicate<JavaClass> COMMAND_CONTROLLER = describe(
            "command controller (implementations of " + COMMAND_API_INTERFACES.stream().map(Class::getSimpleName).toList() + ")",
            javaClass -> COMMAND_API_INTERFACES.stream().anyMatch(javaClass::isAssignableTo));

    static final DescribedPredicate<JavaClass> COMMAND_PROCESSOR = simpleNameEndingWith("CommandProcessor");

    static final DescribedPredicate<JavaClass> OUTBOX_STAGING =
            named(OutboxMessage.class, OutboxRepository.class, OutboxPayloads.class, OutboxRecordMapper.class);

    static final ArchRule QUERY_SIDE_IS_READ_ONLY = noClasses().that(QUERY_SIDE)
            .should().dependOnClassesThat(COMMAND_PROCESSOR
                    .or(assignableTo(Task.class))
                    .or(assignableTo(OrderEventAppender.class))
                    .or(OUTBOX_STAGING)
                    .or(resideInAPackage("org.omslab.common.model.cmd..")))
            .as("P-09 Commands and queries stay separate: the query side must not reach the command path "
                    + "(command processors, tasks, OrderEventAppender, outbox staging, command models)")
            .because("queries read and never change state, " + SEE_POLICIES);

    static final ArchRule COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS = noClasses().that(COMMAND_CONTROLLER)
            .should().dependOnClassesThat().resideInAPackage("org.omslab.common.model.query..")
            .as("P-09 Commands and queries stay separate: the command controller must not use query models")
            .because("commands and queries have separate APIs and models, " + SEE_POLICIES);

    // ---------------------------------------------------------------------------------------------
    // P-10 State transitions go through the state machine and task pipeline
    // ---------------------------------------------------------------------------------------------

    static final Set<String> STATE_WRITE_BUILDER_METHODS = Set.of("state", "cancelState");
    static final Set<String> STATE_WRITE_SETTERS = Set.of("setState", "setCancelState");

    /** A call or a method reference ({@code builder::state}) to an Order state write. */
    static final DescribedPredicate<JavaAccess<?>> ORDER_STATE_WRITE = describe(
            "sets Order state or cancel state (Order builder state/cancelState, Order#setState/setCancelState), "
                    + "by call or method reference",
            access -> {
                if (!(access instanceof JavaCodeUnitAccess<?>)) {
                    return false;
                }
                JavaClass owner = access.getTargetOwner();
                String name = access.getName();
                return (owner.isAssignableTo(Order.OrderBuilder.class) && STATE_WRITE_BUILDER_METHODS.contains(name))
                        || (owner.isAssignableTo(Order.class) && STATE_WRITE_SETTERS.contains(name));
            });

    /**
     * Classes that set Order state outside a pipeline task, each with its reason. The list may only
     * shrink: {@code StateTransitionArchitectureTest#exceptionListHasNoStaleEntries} fails when an entry
     * no longer writes state. A new entry needs a reason and a design decision of its ticket.
     */
    static final Map<Class<?>, String> STATE_WRITE_EXCEPTIONS = Map.of(
            PendingRequestResolver.class,
            "Resolves a child's pending cancel/replace on the parent; called from RippleToParentTask, "
                    + "not itself a Task. Moving it into a task is a separate refactor (SPEC-0109 out of scope).");

    static final DescribedPredicate<JavaClass> ORDER_ITSELF = topLevelIn("Order or its builders",
            describe("Order", javaClass -> javaClass.getName().equals(Order.class.getName())));

    static final DescribedPredicate<JavaClass> TASK_OR_NESTED_IN_TASK = describe("a pipeline Task or nested in one",
            javaClass -> javaClass.isAssignableTo(Task.class) || topLevel(javaClass).isAssignableTo(Task.class));

    static final DescribedPredicate<JavaClass> STATE_WRITE_EXCEPTION = topLevelIn("on the P-10 exception list",
            describe("listed", javaClass -> STATE_WRITE_EXCEPTIONS.keySet().stream()
                    .anyMatch(listed -> listed.getName().equals(javaClass.getName()))));

    static final ArchRule ORDER_STATE_ONLY_IN_TASKS = noClasses()
            .that(not(ORDER_ITSELF)).and(not(TASK_OR_NESTED_IN_TASK)).and(not(STATE_WRITE_EXCEPTION))
            .should().accessTargetWhere(ORDER_STATE_WRITE)
            .as("P-10 State transitions go through the state machine and task pipeline: "
                    + "Order state and cancel state are set only by pipeline tasks")
            .because("a state change outside the task pipeline skips the state machine and the event log, "
                    + SEE_POLICIES);

    // ---------------------------------------------------------------------------------------------
    // P-11 Layering and conventions
    // ---------------------------------------------------------------------------------------------

    static final ArchRule CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE = noClasses().that().resideInAPackage("..api..")
            .and(annotatedWith(RestController.class).or(annotatedWith(Controller.class)))
            .should().dependOnClassesThat(resideInAPackage("org.omslab.core.repository..")
                    .or(assignableTo(org.springframework.data.repository.Repository.class))
                    .or(assignableTo(JdbcOperations.class))
                    .or(assignableTo(NamedParameterJdbcOperations.class))
                    .or(assignableTo(EntityManager.class)))
            .as("P-11 Layering and conventions: controllers call services, never repositories, JDBC or the EntityManager")
            .because(SEE_POLICIES);

    static final ArchRule REPOSITORIES_DO_NOT_DEPEND_UPWARDS = noClasses()
            .that().resideInAPackage("org.omslab.core.repository..")
            .or().areAssignableTo(org.springframework.data.repository.Repository.class)
            .should().dependOnClassesThat(resideInAnyPackage("org.omslab.core.service..", "org.omslab.core.api..")
                    .or(annotatedWith(Service.class))
                    .or(annotatedWith(RestController.class))
                    .or(annotatedWith(Controller.class)))
            .as("P-11 Layering and conventions: repositories do not depend on services or controllers")
            .because(SEE_POLICIES);

    static final ArchRule NO_FIELD_INJECTION = noFields()
            .should().beAnnotatedWith(Autowired.class).orShould().beAnnotatedWith("jakarta.inject.Inject")
            .as("P-11 Layering and conventions: constructor injection only (no field injection)")
            .because(SEE_POLICIES);

    /** ArchUnit's methods() excludes constructors, so an {@code @Autowired} constructor stays legal. */
    static final ArchRule NO_SETTER_INJECTION = noMethods()
            .should().beAnnotatedWith(Autowired.class).orShould().beAnnotatedWith("jakarta.inject.Inject")
            .as("P-11 Layering and conventions: constructor injection only (no setter or method injection)")
            .because(SEE_POLICIES);

    static final ArchRule PRODUCTION_PACKAGES = classes()
            .should().resideInAnyPackage("org.omslab.core..", "org.omslab.common..")
            .as("P-11 Layering and conventions: production classes live in org.omslab.core.. or org.omslab.common..")
            .because(SEE_POLICIES);

    // ---------------------------------------------------------------------------------------------
    // Fixture support
    // ---------------------------------------------------------------------------------------------

    /**
     * Asserts that {@code rule} reports {@code fixture} as a violation: checking the single imported
     * fixture class throws an {@link AssertionError} whose message names the policy and the class.
     */
    static void assertViolation(ArchRule rule, String policyId, Class<?> fixture) {
        AssertionError error = assertThrows(AssertionError.class,
                () -> rule.check(new ClassFileImporter().importClasses(fixture)),
                () -> rule.getDescription() + " did not report " + fixture.getName());
        String message = error.getMessage();
        assertTrue(message.contains(policyId), () -> "failure does not name " + policyId + ":\n" + message);
        assertTrue(message.contains(fixture.getName()), () -> "failure does not name " + fixture.getName() + ":\n" + message);
    }
}
