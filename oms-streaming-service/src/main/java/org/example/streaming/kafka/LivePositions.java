package org.example.streaming.kafka;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import reactor.kafka.receiver.ReceiverPartition;

/**
 * Where this instance goes on reading each partition (SPEC-0176). Its consumer group is new at each start, so the
 * broker has no offset of a partition until its first record is handled, and a consumer that is built again would
 * skip what a quiet partition got meanwhile. The positions are therefore kept here, for as long as the process runs.
 *
 * <p>The first assignment of a topic starts at its end: what was there before is in the snapshots.
 */
@Component
@Slf4j
public class LivePositions {

    private final Set<String> topics;
    private final Set<String> assignedTopics = ConcurrentHashMap.newKeySet();
    private final Map<TopicPartition, Long> next = new ConcurrentHashMap<>();

    public LivePositions(@Value("${streaming.kafka.topics.orders}") String ordersTopic,
            @Value("${streaming.kafka.topics.executions}") String executionsTopic) {
        this.topics = Set.of(ordersTopic, executionsTopic);
    }

    /** Whether both topics are being read, so that no event published from now on is missed. Stays true. */
    public boolean isReading() {
        return assignedTopics.containsAll(topics);
    }

    /** For the receivers' assign listener, which runs in the consumer's poll, where a position can be read and set. */
    public void assigned(Collection<ReceiverPartition> partitions) {
        partitions.stream().collect(Collectors.groupingBy(p -> p.topicPartition().topic())).forEach(this::assigned);
    }

    private void assigned(String topic, List<ReceiverPartition> partitions) {
        boolean first = !assignedTopics.contains(topic);
        for (ReceiverPartition partition : partitions) {
            TopicPartition key = partition.topicPartition();
            Long kept = next.get(key);
            if (first) {
                next.put(key, partition.position());
            } else if (kept != null) {
                partition.seek(kept);
            } else {
                partition.seekToBeginning(); // added to the topic since the start, so all of it is new
            }
        }
        if (first) {
            log.info("Reading {} live from its end, {} partitions", topic, partitions.size());
            assignedTopics.add(topic);
        } else {
            log.info("Reading {} live again, on from the kept positions, {} partitions", topic, partitions.size());
        }
    }

    /**
     * The record was passed on or dead-lettered: a consumer built again goes on after it, also when its offset is lower
     * than the last one, as in a topic that was created again.
     */
    public void handled(String topic, int partition, long offset) {
        next.put(new TopicPartition(topic, partition), offset + 1);
    }
}
