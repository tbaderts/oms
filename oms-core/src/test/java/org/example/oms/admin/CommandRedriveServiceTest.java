package org.example.oms.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.example.common.model.cmd.CommandRedriveResult;
import org.example.kafka.errors.DeadLetters;
import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.kafka.CommandRedriveSender;
import org.example.oms.service.command.HeldKeys;
import org.example.oms.service.command.RecordPosition;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * SPEC-0099 AC-6, AC-7: the command redrive refuses what it cannot redrive before writing anything,
 * writes the original key, value and non-DLT headers back to the command topic, and audits every
 * call once.
 */
class CommandRedriveServiceTest {

    private static final String DLT = "commands.oms-core.DLT";

    private final DeadLetterReader reader = mock(DeadLetterReader.class);
    private final CommandRedriveSender sender = mock(CommandRedriveSender.class);
    private final RedriveAudit audit = mock(RedriveAudit.class);
    private final HeldKeys heldKeys = mock(HeldKeys.class);

    private CommandRedriveService service(boolean kafkaEnabled) {
        return new CommandRedriveService(reader, sender, new DeadLetters("oms-core"), audit, heldKeys, "commands", kafkaEnabled,
                Duration.ofMillis(300));
    }

    private final CommandRedriveService service = service(true);

    private static ConsumerRecord<byte[], byte[]> deadLetter(String originalTopic, byte[] value) {
        RecordHeaders headers = new RecordHeaders();
        if (originalTopic != null) {
            headers.add(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC, originalTopic.getBytes(StandardCharsets.UTF_8));
        }
        headers.add(DeadLetters.DltHeaders.DLT_ORIGINAL_PARTITION, new byte[] {0, 0, 0, 1});
        headers.add(DeadLetters.DltHeaders.DLT_EXCEPTION_FQCN, "x.Boom".getBytes(StandardCharsets.UTF_8));
        headers.add(DeadLetters.HEADER_SOURCE, "consumer".getBytes(StandardCharsets.UTF_8));
        headers.add(DeadLetters.HEADER_SERVICE, "oms-core".getBytes(StandardCharsets.UTF_8));
        headers.add("producer", "venue-sim".getBytes(StandardCharsets.UTF_8));
        headers.add("traceparent", "00-abc-def-01".getBytes(StandardCharsets.UTF_8));
        return new ConsumerRecord<>(DLT, 1, 17L, 0L, TimestampType.CREATE_TIME, 0, 0,
                "ORD-1".getBytes(StandardCharsets.UTF_8), value, headers, Optional.empty());
    }

    @Test
    void otherTopicIs422WithoutKafka() {
        assertThatThrownBy(() -> service.redrive("orders.oms-core.DLT", 0, 1L, "ops-1"))
                .isInstanceOf(NotRedrivableException.class);
        verifyNoInteractions(reader, sender);
        verify(audit).record(eq(Kind.COMMAND), eq("orders.oms-core.DLT/0/1"), eq(Outcome.NOT_REDRIVABLE), eq("ops-1"),
                anyString(), any());
    }

    @Test
    void missingOriginalTopicHeaderIs422() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(deadLetter(null, new byte[] {1}));

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1")).isInstanceOf(NotRedrivableException.class)
                .hasMessageContaining("kafka_dlt-original-topic");
        verifyNoInteractions(sender);
    }

    @Test
    void originalTopicNotCommandTopicIs422() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(deadLetter("executions", new byte[] {1}));

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1")).isInstanceOf(NotRedrivableException.class);
        verifyNoInteractions(sender);
    }

    @Test
    void nullValueIs422() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(deadLetter("commands", null));

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1")).isInstanceOf(NotRedrivableException.class);
        verifyNoInteractions(sender);
    }

    @Test
    void unreachableKafkaIs503AndNothingSent() {
        when(reader.rawRecord(DLT, 1, 17L)).thenThrow(new DeadLetterUnavailableException("broker down"));

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1"))
                .isInstanceOf(DeadLetterUnavailableException.class);
        verifyNoInteractions(sender);
        verify(audit).record(eq(Kind.COMMAND), anyString(), eq(Outcome.UNAVAILABLE), eq("ops-1"), anyString(), any());

        assertThatThrownBy(() -> service(false).redrive(DLT, 1, 17L, "ops-1"))
                .isInstanceOf(DeadLetterUnavailableException.class);
        verify(reader, times(1)).rawRecord(anyString(), anyInt(), anyLong());
        verifyNoInteractions(sender);
    }

    @Test
    void sendFailureOrTimeoutIs503SayingRetryIsSafe() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(deadLetter("commands", new byte[] {1}));
        when(sender.send(any())).thenReturn(CompletableFuture.failedFuture(new RuntimeException("no leader")))
                .thenReturn(new CompletableFuture<>());

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1"))
                .isInstanceOf(DeadLetterUnavailableException.class).hasMessageContaining("retry is safe");
        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1"))
                .isInstanceOf(DeadLetterUnavailableException.class).hasMessageContaining("retry is safe");
    }

    @Test
    void auditedOncePerOutcome() {
        when(reader.rawRecord(DLT, 0, 1L)).thenThrow(new AdminNotFoundException("no record"));
        when(reader.rawRecord(DLT, 0, 2L)).thenThrow(new IllegalStateException("bug"));

        assertThatThrownBy(() -> service.redrive(DLT, 0, 1L, "ops-1")).isInstanceOf(AdminNotFoundException.class);
        assertThatThrownBy(() -> service.redrive(DLT, 0, 2L, "ops-1")).isInstanceOf(IllegalStateException.class);

        verify(audit, times(1)).record(eq(Kind.COMMAND), eq(DLT + "/0/1"), eq(Outcome.NOT_FOUND), eq("ops-1"), anyString(), any());
        verify(audit, times(1)).record(eq(Kind.COMMAND), eq(DLT + "/0/2"), eq(Outcome.ERROR), eq("ops-1"), anyString(), any());
        verify(audit, times(2)).record(any(), anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    void buildsRecordWithOriginalKeyValueAndCleanedHeaders() {
        byte[] value = {0, 0, 0, 0, 7, 42};
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(deadLetter("commands", value));
        when(sender.send(any())).thenReturn(CompletableFuture.completedFuture(
                new RecordMetadata(new TopicPartition("commands", 3), 99L, 0, 0L, 0, 0)));

        CommandRedriveResult result = service.redrive(DLT, 1, 17L, "ops-1");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(sender).send(sent.capture());
        ProducerRecord<String, byte[]> record = sent.getValue();
        assertThat(record.topic()).isEqualTo("commands");
        assertThat(record.partition()).as("partition by key").isNull();
        assertThat(record.key()).isEqualTo("ORD-1");
        assertThat(record.value()).isEqualTo(value);
        List<String> keys = new ArrayList<>();
        for (Header header : record.headers()) {
            keys.add(header.key());
        }
        assertThat(keys).containsExactly("producer", "traceparent", "oms-redrive-of");
        assertThat(new String(record.headers().lastHeader("oms-redrive-of").value(), StandardCharsets.UTF_8))
                .isEqualTo(DLT + "/1/17");

        assertThat(result.getDeadLetterTopic()).isEqualTo(DLT);
        assertThat(result.getDeadLetterPartition()).isEqualTo(1);
        assertThat(result.getDeadLetterOffset()).isEqualTo(17L);
        assertThat(result.getTopic()).isEqualTo("commands");
        assertThat(result.getPartition()).isEqualTo(3);
        assertThat(result.getOffset()).isEqualTo(99L);
        assertThat(result.getKey()).isEqualTo("ORD-1");
        verify(audit).record(eq(Kind.COMMAND), eq(DLT + "/1/17"), eq(Outcome.REDRIVEN), eq("ops-1"), anyString(), any());
        verify(audit, never()).record(any(), anyString(), eq(Outcome.ERROR), anyString(), anyString(), any());
    }

    /** SPEC-0149: the redriven record names the hold it answers, and the marks of being held are gone. */
    @Test
    void aRedriveOfAHeldRecordCarriesItsHoldAndDropsHeldBehind() {
        RecordPosition hold = new RecordPosition("commands", 1, 42L);
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(heldDeadLetter());
        when(heldKeys.isHeld(hold)).thenReturn(true);
        when(heldKeys.earlierHold(hold)).thenReturn(Optional.empty());
        when(sender.send(any())).thenReturn(CompletableFuture.completedFuture(
                new RecordMetadata(new TopicPartition("commands", 1), 99L, 0, 0L, 0, 0)));

        service.redrive(DLT, 1, 17L, "ops-1");

        ProducerRecord<String, byte[]> record = sent();
        assertThat(record.headers().headers(HeldKeys.REDRIVE_HOLD_HEADER)).singleElement()
                .satisfies(header -> assertThat(RecordPosition.of(header)).isEqualTo(hold));
        assertThat(record.headers().lastHeader(HeldKeys.HELD_BEHIND_HEADER)).isNull();
        verify(heldKeys).markRedriven(hold);
    }

    /** SPEC-0149: a dead letter whose hold is gone must not pass another one with a header of an earlier redrive. */
    @Test
    void aRedriveWithoutAHoldCarriesNoneOfAnEarlierRedrive() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(heldDeadLetter());
        when(sender.send(any())).thenReturn(CompletableFuture.completedFuture(
                new RecordMetadata(new TopicPartition("commands", 1), 99L, 0, 0L, 0, 0)));

        service.redrive(DLT, 1, 17L, "ops-1");

        assertThat(sent().headers().lastHeader(HeldKeys.REDRIVE_HOLD_HEADER)).isNull();
        verify(heldKeys, never()).markRedriven(any());
    }

    /** SPEC-0149: neither before an earlier dead letter of the tree was redriven, nor before it was handled. */
    @Test
    void anEarlierDeadLetterOfTheTreeGoesFirst() {
        RecordPosition hold = new RecordPosition("commands", 1, 42L);
        RecordPosition earlier = new RecordPosition("commands", 4, 7L);
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(heldDeadLetter());
        when(heldKeys.isHeld(hold)).thenReturn(true);
        when(heldKeys.earlierHold(hold)).thenReturn(Optional.of(new HeldKeys.EarlierHold(earlier, false)),
                Optional.of(new HeldKeys.EarlierHold(earlier, true)));

        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1")).isInstanceOf(NotRedrivableException.class)
                .hasMessage("Redrive the dead letter of commands/4/7 first, before " + DLT + "/1/17");
        assertThatThrownBy(() -> service.redrive(DLT, 1, 17L, "ops-1")).isInstanceOf(NotRedrivableException.class)
                .hasMessageContaining("commands/4/7 was redriven and is not handled yet");
        verifyNoInteractions(sender);
    }

    /** SPEC-0149: the command is written, so the call has succeeded. */
    @Test
    void aHoldThatCannotBeMarkedDoesNotFailTheRedrive() {
        when(reader.rawRecord(DLT, 1, 17L)).thenReturn(heldDeadLetter());
        when(heldKeys.isHeld(any())).thenReturn(true);
        when(sender.send(any())).thenReturn(CompletableFuture.completedFuture(
                new RecordMetadata(new TopicPartition("commands", 1), 99L, 0, 0L, 0, 0)));
        org.mockito.Mockito.doThrow(new org.springframework.dao.QueryTimeoutException("slow")).when(heldKeys).markRedriven(any());

        assertThat(service.redrive(DLT, 1, 17L, "ops-1").getOffset()).isEqualTo(99L);
    }

    /** The dead letter of commands/1/42, held once before and redriven once before. */
    private static ConsumerRecord<byte[], byte[]> heldDeadLetter() {
        ConsumerRecord<byte[], byte[]> deadLetter = deadLetter("commands", new byte[] {1});
        deadLetter.headers().add(DeadLetters.DltHeaders.DLT_ORIGINAL_OFFSET, new byte[] {0, 0, 0, 0, 0, 0, 0, 42});
        deadLetter.headers().add(HeldKeys.HELD_BEHIND_HEADER, "commands/1/3".getBytes(StandardCharsets.UTF_8));
        deadLetter.headers().add(HeldKeys.REDRIVE_HOLD_HEADER, "commands/1/2".getBytes(StandardCharsets.UTF_8));
        return deadLetter;
    }

    @SuppressWarnings("unchecked")
    private ProducerRecord<String, byte[]> sent() {
        ArgumentCaptor<ProducerRecord<String, byte[]>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(sender).send(sent.capture());
        return sent.getValue();
    }
}
