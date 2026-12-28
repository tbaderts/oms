package org.omslab.core.mapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.omslab.common.model.query.DeadLetterRecordDto;
import org.omslab.common.model.query.DeadLetterTopicDto;
import org.omslab.common.model.query.OutboxMessageDetailDto;
import org.omslab.common.model.query.OutboxMessageDto;
import org.omslab.common.model.query.OutboxSummaryDto;
import org.omslab.core.admin.DeadLetterReader.DeadLetterRecord;
import org.omslab.core.admin.DeadLetterReader.DeadLetterTopic;
import org.omslab.core.admin.OutboxInspector;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/**
 * Maps the operator views (SPEC-0075) to the generated query DTOs. States and payload formats are
 * mapped by name: a value missing from the contract's enums fails compilation here. Timestamps are
 * UTC, as every other query timestamp.
 */
@Mapper(componentModel = "spring")
public interface AdminDtoMapper {

    OutboxSummaryDto toDto(OutboxInspector.Summary summary);

    OutboxMessageDto toDto(OutboxInspector.Entry entry);

    List<OutboxMessageDto> toDtos(List<OutboxInspector.Entry> entries);

    @Mapping(target = ".", source = "entry")
    OutboxMessageDetailDto toDto(OutboxInspector.Detail detail);

    DeadLetterTopicDto toDto(DeadLetterTopic topic);

    List<DeadLetterTopicDto> toTopicDtos(List<DeadLetterTopic> topics);

    DeadLetterRecordDto toDto(DeadLetterRecord record);

    List<DeadLetterRecordDto> toRecordDtos(List<DeadLetterRecord> records);

    default OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
