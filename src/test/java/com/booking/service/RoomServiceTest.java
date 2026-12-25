package com.booking.service;

import com.booking.domain.Room;
import com.booking.domain.RoomStatus;
import com.booking.repository.RoomRepository;
import com.booking.web.error.ApiException;
import com.booking.web.error.ErrorCode;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RoomService}: validation, pagination clamps,
 * optimistic-lock conflict detection and availability search.
 */
@ExtendWith(MockitoExtension.class)
class RoomServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private RoomRepository roomRepository;

    private RoomService service;

    @BeforeEach
    void setUp() {
        service = new RoomService(roomRepository, CLOCK);
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    @Test
    void createTrimsNameAndSetsTimestamps() {
        when(roomRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        Room room = service.create("  Board room  ", 12, "Floor 1");

        assertThat(room.getName()).isEqualTo("Board room");
        assertThat(room.getCapacity()).isEqualTo(12);
        assertThat(room.getStatus()).isEqualTo(RoomStatus.ACTIVE);
        assertThat(room.getCreatedAt()).isEqualTo(NOW);
        verify(roomRepository).save(room);
    }

    @Test
    void createRejectsBlankNameAndNonPositiveCapacity() {
        assertThatThrownBy(() -> service.create("   ", 10, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.create("Room", 0, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    // ------------------------------------------------------------------
    // get / list
    // ------------------------------------------------------------------

    @Test
    void getReturnsRoomOrThrowsNotFound() {
        Room room = new Room("Board room", 12, "Floor 1");
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThat(service.get(roomId)).isSameAs(room);
        assertThatThrownBy(() -> service.get(UUID.randomUUID()))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void listClampsPageAndSizeBounds() {
        when(roomRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);

        service.list(null, null, null, -1, 0);
        verify(roomRepository).findAll(any(Specification.class), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(20);

        service.list(null, null, null, 0, 500);
        verify(roomRepository, org.mockito.Mockito.times(2))
                .findAll(any(Specification.class), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }

    // ------------------------------------------------------------------
    // update / disable
    // ------------------------------------------------------------------

    @Test
    void updateRejectsStaleVersion() {
        Room room = new Room("Board room", 12, "Floor 1");
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.update(roomId, "New name", 15, "Floor 2", 999L))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
    }

    @Test
    void updateSkipsVersionCheckWhenVersionIsNull() {
        Room room = new Room("Board room", 12, "Floor 1");
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        Room updated = service.update(roomId, "New name", 15, "Floor 2", null);

        assertThat(updated.getName()).isEqualTo("New name");
        assertThat(updated.getCapacity()).isEqualTo(15);
        verify(roomRepository).save(room);
    }

    @Test
    void updateRejectsBlankNameAndNonPositiveCapacity() {
        Room room = new Room("Board room", 12, "Floor 1");
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> service.update(roomId, "  ", null, null, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.update(roomId, null, 0, null, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void disableSetsStatus() {
        Room room = new Room("Board room", 12, "Floor 1");
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(roomRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        Room disabled = service.disable(roomId);

        assertThat(disabled.getStatus()).isEqualTo(RoomStatus.DISABLED);
        assertThat(disabled.isActive()).isFalse();
    }

    // ------------------------------------------------------------------
    // findAvailable
    // ------------------------------------------------------------------

    @Test
    void findAvailableRejectsMissingOrInvertedIntervalAndNegativeCapacity() {
        Instant startsAt = NOW.plusSeconds(3600);
        Instant endsAt = NOW.plusSeconds(7200);

        assertThatThrownBy(() -> service.findAvailable(null, endsAt, 5))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.findAvailable(startsAt, null, 5))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.findAvailable(endsAt, startsAt, 5))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.findAvailable(startsAt, endsAt, -1))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void findAvailableTreatsZeroCapacityAsNoMinimum() {
        // The web layer maps a missing (optional) capacity query parameter to 0;
        // the service must treat 0 as "no minimum capacity", not reject it.
        Instant startsAt = NOW.plusSeconds(3600);
        Instant endsAt = NOW.plusSeconds(7200);
        Room room = new Room("Board room", 12, "Floor 1");
        when(roomRepository.findAvailable(startsAt, endsAt, 0)).thenReturn(List.of(room));

        assertThat(service.findAvailable(startsAt, endsAt, 0)).containsExactly(room);
        verify(roomRepository).findAvailable(startsAt, endsAt, 0);
    }

    @Test
    void findAvailableReturnsRepositoryResult() {
        Instant startsAt = NOW.plusSeconds(3600);
        Instant endsAt = NOW.plusSeconds(7200);
        Room room = new Room("Board room", 12, "Floor 1");
        when(roomRepository.findAvailable(startsAt, endsAt, 5)).thenReturn(List.of(room));

        assertThat(service.findAvailable(startsAt, endsAt, 5)).containsExactly(room);
    }

    @Test
    void createRejectsNullName() {
        assertThatThrownBy(() -> service.create(null, 10, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void blankListFiltersAreTreatedAsAbsent() {
        when(roomRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        service.list("  ", null, "  ", 0, 20);

        ArgumentCaptor<Specification<Room>> captor = ArgumentCaptor.forClass((Class) Specification.class);
        verify(roomRepository).findAll(captor.capture(), any(Pageable.class));
        // Checked for the service call and for the repository filter on its own.
        for (Specification<Room> specification : List.of(captor.getValue(),
                RoomRepository.matchingFilters("  ", null, "  "))) {
            Root<Room> root = mock(Root.class);
            specification.toPredicate(root, mock(CriteriaQuery.class), mock(CriteriaBuilder.class));
            verifyNoInteractions(root);
        }
    }
}
