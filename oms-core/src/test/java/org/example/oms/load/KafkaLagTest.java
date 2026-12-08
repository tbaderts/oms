package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeTopicsResult;
import org.apache.kafka.clients.admin.ListConsumerGroupOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-4: a consumer group's backlog on a topic is read from Kafka offsets, read-only. */
class KafkaLagTest {

    @Test
    void sumsLogEndMinusCommittedPerPartition() {
        Admin admin = mock(Admin.class);
        Node node = new Node(1, "broker", 9092);
        TopicDescription topic = new TopicDescription("oms_orders", false, List.of(
                new TopicPartitionInfo(0, node, List.of(node), List.of(node)),
                new TopicPartitionInfo(1, node, List.of(node), List.of(node)),
                new TopicPartitionInfo(2, node, List.of(node), List.of(node))));
        DescribeTopicsResult described = mock(DescribeTopicsResult.class);
        when(described.allTopicNames()).thenReturn(KafkaFuture.completedFuture(Map.of("oms_orders", topic)));
        when(admin.describeTopics(anyCollection())).thenReturn(described);

        TopicPartition p0 = new TopicPartition("oms_orders", 0);
        TopicPartition p1 = new TopicPartition("oms_orders", 1);
        TopicPartition p2 = new TopicPartition("oms_orders", 2);
        ListOffsetsResult latest = mock(ListOffsetsResult.class);
        when(latest.all()).thenReturn(KafkaFuture.completedFuture(Map.of(
                p0, new ListOffsetsResult.ListOffsetsResultInfo(100, -1, Optional.empty()),
                p1, new ListOffsetsResult.ListOffsetsResultInfo(50, -1, Optional.empty()),
                p2, new ListOffsetsResult.ListOffsetsResultInfo(7, -1, Optional.empty()))));
        when(admin.listOffsets(anyMap())).thenReturn(latest);

        ListConsumerGroupOffsetsResult committed = mock(ListConsumerGroupOffsetsResult.class);
        // p2 has no committed offset: the group has not consumed it at all, so all of it counts.
        when(committed.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(Map.of(
                p0, new OffsetAndMetadata(90),
                p1, new OffsetAndMetadata(50),
                new TopicPartition("other_topic", 0), new OffsetAndMetadata(1))));
        when(admin.listConsumerGroupOffsets(eq("exchange-simulator"))).thenReturn(committed);

        try (KafkaLag lag = new KafkaLag(admin)) {
            assertEquals(10 + 0 + 7, lag.lag("exchange-simulator", "oms_orders"));
        }

        verify(admin, never()).alterConsumerGroupOffsets(any(), any());
        verify(admin, never()).deleteConsumerGroupOffsets(any(), any());
        verify(admin).close(any());
    }
}
