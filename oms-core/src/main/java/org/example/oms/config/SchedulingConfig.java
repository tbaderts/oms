package org.example.oms.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} methods: the outbox relay's poll, partition maintenance, retention,
 * reconciliation and the replication heartbeat. Off in the read-only query profile (SPEC-0021), so a
 * query instance never runs a job, whatever the individual job flags say.
 */
@Configuration
@EnableScheduling
@Profile("!query")
public class SchedulingConfig {}
