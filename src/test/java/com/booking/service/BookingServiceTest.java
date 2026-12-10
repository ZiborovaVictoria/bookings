package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Booking;
import com.booking.domain.BookingStatus;
import com.booking.domain.Room;
import com.booking.repository.BookingRepository;
import com.booking.repository.RoomRepository;
import com.booking.web.error.ApiException;
import com.booking.web.error.ApiExceptions;
import com.booking.web.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link BookingService} booking rules (spec section 3.2):
 * validation order, rate limiting, overlap detection, confirmation deadline
 * and expiry. Repositories are mocked, the clock is fixed.
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private RoomRepository roomRepository;

    private BookingService service;

    @BeforeEach
    void setUp() {
        BookingProperties properties = new BookingProperties(
                Duration.ofHours(8), Duration.ofHours(1), Duration.ZERO,
                Duration.ofMinutes(1), 3, Duration.ofHours(1), 30);
        service = new BookingService(bookingRepository, roomRepository, properties, CLOCK);
    }

    private static Room activeRoom() {
        return new Room("Board room", 10, "Floor 1");
    }

    private void stubSuccessfulCreate(UUID roomId, Room room) {
        when(roomRepository.lockByIdForUpdate(roomId)).thenReturn(Optional.of(room));
        when(bookingRepository.findOverlapping(eq(roomId), any(), any())).thenReturn(List.of());
        when(bookingRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    @Test
    void createTrimsTitleAndAppliesConfirmationDeadline() {
        UUID roomId = UUID.randomUUID();
        stubSuccessfulCreate(roomId, activeRoom());
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        Booking booking = service.create(roomId, "user-1", "  Sprint planning  ",
                startsAt, startsAt.plus(2, ChronoUnit.HOURS));

        assertThat(booking.getTitle()).isEqualTo("Sprint planning");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.PENDING);
        assertThat(booking.getConfirmationDeadline()).isEqualTo(startsAt.minus(Duration.ofHours(1)));
        verify(bookingRepository).save(booking);
    }

    @Test
    void createFallsBackToNowPlus15MinutesWhenDeadlineIsNotInTheFuture() {
        UUID roomId = UUID.randomUUID();
        stubSuccessfulCreate(roomId, activeRoom());
        // startsAt = now + 10 min; deadline = startsAt - 1h = now - 50 min -> fallback.
        Instant startsAt = NOW.plus(10, ChronoUnit.MINUTES);

        Booking booking = service.create(roomId, "user-1", "Quick sync",
                startsAt, startsAt.plus(5, ChronoUnit.MINUTES));

        assertThat(booking.getConfirmationDeadline()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void createRejectsBlankOrganizerAndTitle() {
        UUID roomId = UUID.randomUUID();
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "  ", "Title", startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "   ", startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void createRejectsNullDatesAndInvertedOrZeroLengthIntervals() {
        UUID roomId = UUID.randomUUID();
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title", null, startsAt))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title", startsAt, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title", startsAt, startsAt))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt.plusSeconds(3600), startsAt))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void createRejectsBookingsInThePast() {
        UUID roomId = UUID.randomUUID();

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                NOW.minusSeconds(60), NOW.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void createRejectsBookingsBeforeMinLeadTime() {
        BookingProperties strictLeadTime = new BookingProperties(
                Duration.ofHours(8), Duration.ofHours(1), Duration.ofMinutes(30),
                Duration.ofMinutes(1), 3, Duration.ofHours(1), 30);
        BookingService strictService =
                new BookingService(bookingRepository, roomRepository, strictLeadTime, CLOCK);
        UUID roomId = UUID.randomUUID();
        // After "now" but less than 30 minutes ahead.
        Instant startsAt = NOW.plus(10, ChronoUnit.MINUTES);

        assertThatThrownBy(() -> strictService.create(roomId, "user-1", "Title",
                startsAt, startsAt.plusSeconds(600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void createRejectsBookingsLongerThanMaxDuration() {
        UUID roomId = UUID.randomUUID();
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt, startsAt.plus(Duration.ofHours(9))))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void createAppliesRateLimitPerOrganizer() {
        UUID roomId = UUID.randomUUID();
        when(bookingRepository.countByOrganizerIdAndCreatedAtAfter(eq("user-1"), any()))
                .thenReturn(3L); // limit is 3

        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOfSatisfying(ApiExceptions.RateLimitException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        verify(roomRepository, never()).lockByIdForUpdate(any());
    }

    @Test
    void createRejectsMissingRoom() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.lockByIdForUpdate(roomId)).thenReturn(Optional.empty());
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void createRejectsDisabledRoom() {
        UUID roomId = UUID.randomUUID();
        Room disabled = activeRoom();
        disabled.disable();
        when(roomRepository.lockByIdForUpdate(roomId)).thenReturn(Optional.of(disabled));
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.BOOKING_CONFLICT);
    }

    @Test
    void createRejectsOverlappingBooking() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.lockByIdForUpdate(roomId)).thenReturn(Optional.of(activeRoom()));
        when(bookingRepository.findOverlapping(eq(roomId), any(), any()))
                .thenReturn(List.of(new Booking(activeRoom(), "other", "Taken",
                        NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600),
                        NOW)));
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> service.create(roomId, "user-1", "Title",
                startsAt, startsAt.plusSeconds(3600)))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.BOOKING_CONFLICT);
    }

    // ------------------------------------------------------------------
    // get
    // ------------------------------------------------------------------

    @Test
    void getReturnsBookingOrThrowsNotFound() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThat(service.get(bookingId)).isSameAs(booking);
        assertThatThrownBy(() -> service.get(UUID.randomUUID()))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    // ------------------------------------------------------------------
    // search
    // ------------------------------------------------------------------

    @Test
    void searchRejectsUnknownRoom() {
        when(roomRepository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.search(UUID.randomUUID(), null, null, null, 0, 20))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void searchClampsPageAndSizeBounds() {
        when(bookingRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);

        service.search(null, null, null, null, -5, 0);
        verify(bookingRepository).findAll(any(Specification.class), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(20);

        service.search(null, null, null, null, 0, 150);
        verify(bookingRepository, org.mockito.Mockito.times(2))
                .findAll(any(Specification.class), captor.capture());
        assertThat(captor.getValue().getPageNumber()).isZero();
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void searchUsesDefaultPagingWhenParamsAreZero() {
        when(bookingRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        service.search(null, null, null, null, 0, 0);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(bookingRepository).findAll(any(Specification.class), captor.capture());
        // The service always sorts by startsAt descending, even for default paging.
        assertThat(captor.getValue()).isEqualTo(
                PageRequest.of(0, 20, Sort.by("startsAt").descending()));
    }

    // ------------------------------------------------------------------
    // confirm / cancel
    // ------------------------------------------------------------------

    @Test
    void confirmIsIdempotentForConfirmedBooking() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        booking.setTimestamps(NOW);
        booking.confirm(NOW);
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        com.booking.domain.BookingResult result = service.confirm(bookingId);

        // Idempotent re-confirmation yields AlreadyConfirmed and saves nothing.
        assertThat(result).isInstanceOf(com.booking.domain.BookingResult.AlreadyConfirmed.class);
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void confirmOfPendingBookingReturnsConfirmedResultWithRecordPattern() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        booking.setTimestamps(NOW);
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        com.booking.domain.BookingResult result = service.confirm(bookingId);

        // Record pattern deconstruction of the sealed result (section 12).
        if (result instanceof com.booking.domain.BookingResult.Confirmed(Booking b, Instant at)) {
            assertThat(b).isSameAs(booking);
            assertThat(at).isEqualTo(NOW);
        } else {
            throw new AssertionError("Expected Confirmed, got " + result);
        }
        verify(bookingRepository).save(booking);
    }

    @Test
    void confirmOfCancelledBookingPropagatesIllegalState() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        booking.setTimestamps(NOW);
        booking.cancel();
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        // The web layer maps IllegalStateException to 409 BOOKING_CONFLICT.
        assertThatThrownBy(() -> service.confirm(bookingId))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void confirmAfterDeadlinePropagatesIllegalState() {
        // Deadline is in the past relative to the fixed clock (NOW), so
        // service.confirm -> booking.confirm(NOW) must raise IllegalStateException.
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600),
                NOW.minusSeconds(60));
        booking.setTimestamps(NOW);
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThatThrownBy(() -> service.confirm(bookingId))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cancelIsIdempotentAndTransitionsPendingBooking() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        booking.setTimestamps(NOW);
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(bookingRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        com.booking.domain.BookingResult first = service.cancel(bookingId);
        com.booking.domain.BookingResult second = service.cancel(bookingId);

        // Record patterns deconstruct the sealed results (section 12).
        if (first instanceof com.booking.domain.BookingResult.Cancelled(Booking b, boolean fresh)) {
            assertThat(b).isSameAs(booking);
            assertThat(fresh).isFalse();
        } else {
            throw new AssertionError("Expected fresh Cancelled, got " + first);
        }
        if (second instanceof com.booking.domain.BookingResult.Cancelled(_, boolean repeated)) {
            assertThat(repeated).isTrue();
        } else {
            throw new AssertionError("Expected idempotent Cancelled, got " + second);
        }
        verify(bookingRepository, org.mockito.Mockito.times(1)).save(booking);
    }

    @Test
    void cancelOfExpiredBookingPropagatesIllegalState() {
        Booking booking = new Booking(activeRoom(), "user-1", "Title",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600), NOW);
        booking.setTimestamps(NOW);
        booking.expire();
        UUID bookingId = UUID.randomUUID();
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        assertThatThrownBy(() -> service.cancel(bookingId))
                .isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------------------------
    // command record (section 12: records for command DTOs)
    // ------------------------------------------------------------------

    @Test
    void commandRecordValidatesInputInCompactConstructor() {
        Room room = activeRoom();
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        assertThatThrownBy(() -> new BookingCommand(room, " ", "Title",
                startsAt, startsAt.plusSeconds(3600), Duration.ofHours(8), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BookingCommand(room, "user-1", "  ",
                startsAt, startsAt.plusSeconds(3600), Duration.ofHours(8), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void commandRecordCreateAppliesSameBookingRules() {
        Room room = activeRoom();
        when(roomRepository.lockByIdForUpdate(any())).thenReturn(Optional.of(room));
        when(bookingRepository.findOverlapping(any(), any(), any())).thenReturn(List.of());
        when(bookingRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        BookingCommand command = new BookingCommand(room, "user-1", "  Trimmed command  ",
                startsAt, startsAt.plus(2, ChronoUnit.HOURS), Duration.ofHours(8), Duration.ZERO);

        Booking booking = service.create(command);

        assertThat(booking.getTitle()).isEqualTo("Trimmed command");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.PENDING);
        assertThat(booking.getConfirmationDeadline()).isEqualTo(startsAt.minus(Duration.ofHours(1)));
        verify(bookingRepository).save(booking);
    }

    @Test
    void commandRecordCreateRejectsTooLongDuration() {
        Room room = activeRoom();
        Instant startsAt = NOW.plus(1, ChronoUnit.DAYS);

        BookingCommand command = new BookingCommand(room, "user-1", "Marathon",
                startsAt, startsAt.plus(Duration.ofHours(9)), Duration.ofHours(8), Duration.ZERO);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    // ------------------------------------------------------------------
    // expireOverdue
    // ------------------------------------------------------------------

    @Test
    void expireOverdueExpiresPendingBookingsPastDeadline() {
        Booking first = new Booking(activeRoom(), "user-1", "First",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600),
                NOW.minusSeconds(60));
        Booking second = new Booking(activeRoom(), "user-2", "Second",
                NOW.plus(1, ChronoUnit.DAYS), NOW.plus(1, ChronoUnit.DAYS).plusSeconds(3600),
                NOW.minusSeconds(120));
        first.setTimestamps(NOW);
        second.setTimestamps(NOW);
        when(bookingRepository.findExpiredPending(NOW)).thenReturn(List.of(first, second));

        int expired = service.expireOverdue();

        assertThat(expired).isEqualTo(2);
        assertThat(first.getStatus()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(second.getStatus()).isEqualTo(BookingStatus.EXPIRED);
        // Managed entities are persisted by dirty checking, not by save().
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void expireOverdueReturnsZeroWhenNothingIsOverdue() {
        when(bookingRepository.findExpiredPending(NOW)).thenReturn(List.of());

        assertThat(service.expireOverdue()).isZero();
    }
}
