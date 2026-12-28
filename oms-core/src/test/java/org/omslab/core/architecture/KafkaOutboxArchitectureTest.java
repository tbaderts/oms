package org.omslab.core.architecture;

import static org.omslab.core.architecture.ArchitectureRules.KAFKA_ONLY_THROUGH_OUTBOX;
import static org.omslab.core.architecture.ArchitectureRules.assertViolation;

import org.omslab.archfixtures.P06CommandRedriveSenderFixture;
import org.omslab.archfixtures.P06DeadLetterSenderFixture;
import org.omslab.archfixtures.P06KafkaTemplateFixture;
import org.omslab.archfixtures.P06MessagePublisherFixture;
import org.junit.jupiter.api.Test;

/** SPEC-0109 AC-1: P-06 Kafka only through the transactional outbox. */
class KafkaOutboxArchitectureTest {

    @Test
    void productionClassesComply() {
        KAFKA_ONLY_THROUGH_OUTBOX.check(OmsCoreClasses.get());
    }

    @Test
    void reportsKafkaTemplateOutsideAllowedSet() {
        assertViolation(KAFKA_ONLY_THROUGH_OUTBOX, "P-06", P06KafkaTemplateFixture.class);
    }

    @Test
    void reportsMessagePublisherOutsideAllowedSet() {
        assertViolation(KAFKA_ONLY_THROUGH_OUTBOX, "P-06", P06MessagePublisherFixture.class);
    }

    @Test
    void reportsDeadLetterSenderOutsideAllowedSet() {
        assertViolation(KAFKA_ONLY_THROUGH_OUTBOX, "P-06", P06DeadLetterSenderFixture.class);
    }

    /** SPEC-0099: the command-redrive port is the approved exception for CommandRedriveService only. */
    @Test
    void reportsCommandRedriveSenderOutsideAllowedSet() {
        assertViolation(KAFKA_ONLY_THROUGH_OUTBOX, "P-06", P06CommandRedriveSenderFixture.class);
    }
}
