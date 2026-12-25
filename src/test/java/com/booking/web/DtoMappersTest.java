package com.booking.web;

import com.booking.api.model.BookingResponse;
import com.booking.api.model.RoomPage;
import com.booking.api.model.RoomResponse;
import com.booking.api.model.RoomStatisticsEntry;
import com.booking.domain.Booking;
import com.booking.domain.BookingStatus;
import com.booking.domain.Room;
import com.booking.domain.RoomStatistics;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the DTO mappers (server-side generated models).
 */
class DtoMappersTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final OffsetDateTime NOW_OFFSET = NOW.atOffset(ZoneOffset.UTC);

    @Test
    void roomDtoMapsAllFieldsIncludingNullLocation() {
        Room room = new Room("Board room", 12, null);
        room.setTimestamps(NOW);

        RoomResponse dto = DtoMappers.toDto(room);

        assertThat(dto.getName()).isEqualTo("Board room");
        assertThat(dto.getCapacity()).isEqualTo(12);
        assertThat(dto.getLocation()).isNull();
        assertThat(dto.getStatus()).isEqualTo(com.booking.api.model.RoomStatus.ACTIVE);
        assertThat(dto.getCreatedAt()).isEqualTo(NOW_OFFSET);
        assertThat(dto.getUpdatedAt()).isEqualTo(NOW_OFFSET);
        assertThat(dto.getVersion()).isZero();
    }

    @Test
    void bookingDtoMapsAllFields() {
        Room room = new Room("Board room", 12, "Floor 1");
        room.setTimestamps(NOW);
        Booking booking = new Booking(room, "user-1", "Sprint planning",
                NOW.plusSeconds(86400), NOW.plusSeconds(90000), NOW.plusSeconds(82800));
        booking.setTimestamps(NOW);

        BookingResponse dto = DtoMappers.toDto(booking);

        assertThat(dto.getRoomId()).isEqualTo(room.getId());
        assertThat(dto.getOrganizerId()).isEqualTo("user-1");
        assertThat(dto.getTitle()).isEqualTo("Sprint planning");
        assertThat(dto.getStartsAt()).isEqualTo(NOW.plusSeconds(86400).atOffset(ZoneOffset.UTC));
        assertThat(dto.getEndsAt()).isEqualTo(NOW.plusSeconds(90000).atOffset(ZoneOffset.UTC));
        assertThat(dto.getStatus()).isEqualTo(com.booking.api.model.BookingStatus.PENDING);
        assertThat(dto.getConfirmationDeadline()).isEqualTo(NOW.plusSeconds(82800).atOffset(ZoneOffset.UTC));
        assertThat(dto.getCreatedAt()).isEqualTo(NOW_OFFSET);
        assertThat(dto.getUpdatedAt()).isEqualTo(NOW_OFFSET);
        assertThat(dto.getVersion()).isZero();
    }

    @Test
    void roomPageMapsItemsAndMetadata() {
        Room room = new Room("Board room", 12, "Floor 1");
        room.setTimestamps(NOW);
        PageImpl<Room> page = new PageImpl<>(List.of(room), PageRequest.of(2, 10), 21);

        RoomPage dto = DtoMappers.toRoomPage(page);

        assertThat(dto.getItems()).hasSize(1);
        assertThat(dto.getPage()).isEqualTo(2);
        assertThat(dto.getSize()).isEqualTo(10);
        assertThat(dto.getTotalElements()).isEqualTo(21);
        assertThat(dto.getTotalPages()).isEqualTo(3);
    }

    @Test
    void statisticsEntryMapsAllFields() {
        RoomStatistics stats = new RoomStatistics(UUID.randomUUID(), LocalDate.parse("2026-06-01"),
                4, 14400, NOW);

        RoomStatisticsEntry dto = DtoMappers.toDto(stats);

        assertThat(dto.getConfirmedCount()).isEqualTo(4);
        assertThat(dto.getOccupiedSeconds()).isEqualTo(14400);
        assertThat(dto.getCalculatedAt()).isEqualTo(NOW_OFFSET);
    }

    @Test
    void toInstantHandlesNullAndConverts() {
        assertThat(DtoMappers.toInstant(null)).isNull();
        assertThat(DtoMappers.toInstant(NOW_OFFSET)).isEqualTo(NOW);
    }

    @Test
    void statisticsEntryKeepsMissingCalculationTimeNull() {
        RoomStatistics stats = new RoomStatistics(UUID.randomUUID(), LocalDate.parse("2026-06-01"));

        assertThat(DtoMappers.toDto(stats).getCalculatedAt()).isNull();
    }
}
