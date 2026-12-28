package org.example.streaming.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import reactor.kafka.receiver.ReceiverPartition;

/** SPEC-0176 AC-5: where a consumer that is built again goes on. */
class LivePositionsTest {

    private final LivePositions positions = new LivePositions("orders", "fills");

    @Test
    void readingOnceBothTopicsHaveAPartition() {
        assertThat(positions.isReading()).isFalse();
        positions.assigned(List.of());
        positions.assigned(List.of(at("orders", 0, 7)));
        assertThat(positions.isReading()).as("the fills are not read yet").isFalse();
        positions.assigned(List.of(at("fills", 0, 0)));
        assertThat(positions.isReading()).isTrue();
        positions.assigned(List.of());
        assertThat(positions.isReading()).as("a lost assignment does not lead back").isTrue();
    }

    @Test
    void aQuietPartitionGoesOnWhereItsTopicEndedAtTheStart() {
        ReceiverPartition first = at("orders", 0, 7);
        positions.assigned(List.of(first));
        verify(first, never()).seek(anyLong());

        ReceiverPartition again = at("orders", 0, 12); // latest, as the broker has no offset
        positions.assigned(List.of(again));
        verify(again).seek(7);
    }

    @Test
    void aUsedPartitionGoesOnAfterTheLastHandledRecord() {
        positions.assigned(List.of(at("orders", 0, 7), at("orders", 1, 3)));
        positions.handled("orders", 0, 7);
        positions.handled("orders", 0, 8);

        ReceiverPartition used = at("orders", 0, 20);
        ReceiverPartition quiet = at("orders", 1, 20);
        positions.assigned(List.of(used, quiet));
        verify(used).seek(9);
        verify(quiet).seek(3);
    }

    /** Its offsets start at 0 again: a higher one from before would skip what the broker has now. */
    @Test
    void aTopicThatWasCreatedAgainGoesOnAtItsNewOffsets() {
        positions.assigned(List.of(at("orders", 0, 5000)));
        positions.handled("orders", 0, 200);

        ReceiverPartition again = at("orders", 0, 211);
        positions.assigned(List.of(again));
        verify(again).seek(201);
    }

    @Test
    void aPartitionAddedToTheTopicIsReadFromItsBeginning() {
        positions.assigned(List.of(at("orders", 0, 7)));

        ReceiverPartition added = at("orders", 1, 5);
        positions.assigned(List.of(at("orders", 0, 7), added));
        verify(added).seekToBeginning();
    }

    /** Then the consumer ends and is built again; nobody could subscribe meanwhile. */
    @Test
    void aFailedFirstAssignmentCountsAsNone() {
        ReceiverPartition broken = at("orders", 1, 0);
        when(broken.position()).thenThrow(new IllegalStateException("no broker"));
        List<ReceiverPartition> partitions = List.of(at("orders", 0, 7), broken);
        assertThatThrownBy(() -> positions.assigned(partitions)).hasMessage("no broker");

        ReceiverPartition again = at("orders", 0, 9);
        positions.assigned(List.of(again, at("orders", 1, 2)));
        verify(again, never()).seek(anyLong());
    }

    private static ReceiverPartition at(String topic, int partition, long position) {
        ReceiverPartition mock = mock(ReceiverPartition.class);
        when(mock.topicPartition()).thenReturn(new TopicPartition(topic, partition));
        when(mock.position()).thenReturn(position);
        return mock;
    }
}
