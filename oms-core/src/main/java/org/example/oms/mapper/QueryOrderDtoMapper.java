package org.example.oms.mapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.example.common.model.Order;
import org.example.common.model.query.OrderDto;
import org.example.common.model.query.PageMetadata;
import org.example.common.model.query.PagedOrderDto;
import org.example.oms.service.OrderSearchResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;
import org.springframework.data.domain.Page;

/**
 * Mapper for converting domain Order entities to OpenAPI-generated query DTOs. Maps to simple
 * PagedOrderDto format with content list and page metadata.
 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface QueryOrderDtoMapper {

    /** Maps a domain Order entity to the generated OrderDto for query responses. */
    @Mapping(target = "transactTime", source = "transactTime", qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "expireTime", source = "expireTime", qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "sendingTime", source = "sendingTime", qualifiedByName = "toOffsetDateTime")
    @Mapping(
            target = "orderReceivedTime",
            source = "orderReceivedTime",
            qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "ackTime", source = "ackTime", qualifiedByName = "toOffsetDateTime")
    @Mapping(
            target = "marketSendTime",
            source = "marketSendTime",
            qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "marketAckTime", source = "marketAckTime", qualifiedByName = "toOffsetDateTime")
    @Mapping(target = "notices", source = "notices", qualifiedByName = "notices")
    OrderDto toOrderDto(Order order);

    /** The order's notices (SPEC-0094): always a list, empty when it has none. */
    @Named("notices")
    default List<org.example.common.model.query.OrderNotice> toNotices(List<org.example.common.model.OrderNotice> notices) {
        List<org.example.common.model.query.OrderNotice> mapped = new ArrayList<>();
        if (notices != null) {
            for (org.example.common.model.OrderNotice notice : notices) {
                mapped.add(new org.example.common.model.query.OrderNotice()
                        .type(notice.type())
                        .severity(org.example.common.model.query.NoticeSeverity.valueOf(notice.severity().name()))
                        .text(notice.text())
                        .time(toOffsetDateTime(notice.time())));
            }
        }
        return mapped;
    }

    /** Converts Instant to OffsetDateTime using UTC. */
    @Named("toOffsetDateTime")
    default OffsetDateTime toOffsetDateTime(Instant instant) {
        if (instant == null) {
            return null;
        }
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** MapStruct auto-conversion method for Instant to OffsetDateTime. */
    default OffsetDateTime map(Instant instant) {
        return toOffsetDateTime(instant);
    }

    /**
     * One order for {@code getOrder} and {@code getOrderTree} (SPEC-0021), with its eventVersion: the
     * order row's version, as search sets it, and null for an order without events (version 0).
     */
    @Named("withEventVersion")
    default OrderDto toOrderDtoWithEventVersion(Order order) {
        OrderDto dto = toOrderDto(order);
        if (dto != null) {
            dto.setEventVersion(order.getTxNr() > 0 ? order.getTxNr() : null);
        }
        return dto;
    }

    /** {@link #toOrderDtoWithEventVersion} for each order, in list order. */
    @Named("allWithEventVersion")
    default List<OrderDto> toOrderDtosWithEventVersion(List<Order> orders) {
        return orders.stream().map(this::toOrderDtoWithEventVersion).collect(Collectors.toList());
    }

    /** Maps a list of Order entities to OrderDto list. */
    default List<OrderDto> toOrderDtos(List<Order> orders) {
        if (orders == null) {
            return new ArrayList<>();
        }
        return orders.stream().map(this::toOrderDto).collect(Collectors.toList());
    }

    /**
     * Converts a search result to PagedOrderDto, setting each order's eventVersion (null when the
     * order has no events).
     */
    default PagedOrderDto toPagedOrderDto(OrderSearchResult result) {
        PagedOrderDto paged = toPagedOrderDto(result.orders());
        for (OrderDto dto : paged.getContent()) {
            dto.setEventVersion(result.eventVersions().get(dto.getOrderId()));
        }
        return paged;
    }

    /** Converts a Spring Data Page of Orders to simple PagedOrderDto. */
    default PagedOrderDto toPagedOrderDto(Page<Order> page) {
        if (page == null) {
            return PagedOrderDto.builder().build();
        }

        // Convert orders to DTOs
        List<OrderDto> orderDtos = toOrderDtos(page.getContent());

        // Build page metadata - use Integer types as expected by PageMetadata
        PageMetadata pageMetadata =
                PageMetadata.builder()
                        .size(page.getSize())
                        .totalElements((int) page.getTotalElements())
                        .totalPages(page.getTotalPages())
                        .number(page.getNumber())
                        .build();

        // Build final paged DTO with content and page metadata
        return PagedOrderDto.builder().content(orderDtos).page(pageMetadata).build();
    }
}
