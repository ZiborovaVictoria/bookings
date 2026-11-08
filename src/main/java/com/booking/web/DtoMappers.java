package com.booking.web;

import com.booking.api.model.BookingPage;
import com.booking.api.model.BookingResponse;
import com.booking.api.model.BookingStatus;
import com.booking.api.model.CreateBookingRequest;
import com.booking.api.model.CreateRoomRequest;
import com.booking.api.model.RoomPage;
import com.booking.api.model.RoomResponse;
import com.booking.api.model.RoomStatisticsEntry;
import com.booking.api.model.RoomStatus;
import com.booking.api.model.UpdateRoomRequest;
import com.booking.domain.Booking;
import com.booking.domain.Room;
import com.booking.domain.RoomStatistics;
import org.springframework.data.domain.Page;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Mappers between domain entities and the generated API DTOs.
 * <p>
 * All instants are converted to OffsetDateTime in UTC - time is stored in UTC
 * and serialized as ISO-8601 with the UTC offset.
 */
public final class DtoMappers {

    private DtoMappers() {
    }

    public static RoomResponse toDto(Room room) {
        // The generated required-args constructor excludes the nullable
        // location property, so every field is set via the fluent API.
        return new RoomResponse()
                .id(room.getId())
                .name(room.getName())
                .capacity(room.getCapacity())
                .location(room.getLocation())
                .status(RoomStatus.valueOf(room.getStatus().name()))
                .createdAt(toOffsetDateTime(room.getCreatedAt()))
                .updatedAt(toOffsetDateTime(room.getUpdatedAt()))
                .version(room.getVersion());
    }

    public static BookingResponse toDto(Booking booking) {
        return new BookingResponse(
                booking.getId(),
                booking.getRoomId(),
                booking.getOrganizerId(),
                booking.getTitle(),
                toOffsetDateTime(booking.getStartsAt()),
                toOffsetDateTime(booking.getEndsAt()),
                BookingStatus.valueOf(booking.getStatus().name()),
                toOffsetDateTime(booking.getConfirmationDeadline()),
                toOffsetDateTime(booking.getCreatedAt()),
                toOffsetDateTime(booking.getUpdatedAt()),
                booking.getVersion());
    }

    public static RoomPage toRoomPage(Page<Room> page) {
        List<RoomResponse> items = page.getContent().stream().map(DtoMappers::toDto).toList();
        return new RoomPage(items, page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    public static BookingPage toBookingPage(Page<Booking> page) {
        List<BookingResponse> items = page.getContent().stream().map(DtoMappers::toDto).toList();
        return new BookingPage(items, page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    public static RoomStatisticsEntry toDto(RoomStatistics stats) {
        return new RoomStatisticsEntry(
                stats.getRoomId(),
                stats.getDay(),
                stats.getConfirmedCount(),
                stats.getOccupiedSeconds(),
                toOffsetDateTime(stats.getCalculatedAt()));
    }

    public static Instant toInstant(java.time.OffsetDateTime dateTime) {
        return dateTime == null ? null : dateTime.toInstant();
    }

    private static java.time.OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
