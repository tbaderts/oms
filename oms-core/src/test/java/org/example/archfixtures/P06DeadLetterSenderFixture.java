package org.example.archfixtures;

import org.example.oms.kafka.errors.DeadLetterSender;

/** SPEC-0109 fixture: publishes through the DeadLetterSender port outside the P-06 allowed set. */
public class P06DeadLetterSenderFixture {

    DeadLetterSender deadLetterSender;
}
