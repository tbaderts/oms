package org.example.archfixtures;

import org.springframework.kafka.core.KafkaTemplate;

/** SPEC-0109 fixture: uses a KafkaTemplate outside the P-06 allowed set. */
public class P06KafkaTemplateFixture {

    KafkaTemplate<String, Object> kafkaTemplate;
}
