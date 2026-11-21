package com.booking;

import com.booking.client.ApiClient;
import com.booking.client.api.AdminApi;
import com.booking.client.api.BookingsApi;
import com.booking.client.api.RoomsApi;
import com.booking.client.api.StatisticsApi;
import com.booking.client.model.BookingPage;
import com.booking.client.model.BookingResponse;
import com.booking.client.model.BookingStatus;
import com.booking.client.model.CreateBookingRequest;
import com.booking.client.model.CreateRoomRequest;
import com.booking.client.model.JobRunResponse;
import com.booking.client.model.Problem;
import com.booking.client.model.RoomPage;
import com.booking.client.model.RoomResponse;
import com.booking.client.model.RoomStatus;
import com.booking.client.model.RoomStatisticsEntry;
import com.booking.client.model.UpdateRoomRequest;
import com.booking.service.BookingService;
import com.booking.service.StatisticsService;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.client.RestClientResponseException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract integration tests for the booking API.
 * <p>
 * Every HTTP interaction goes through the generated Java client
 * ({@code com.booking.client.*}), so the tests verify the OpenAPI contract
 * itself rather than hand-written HTTP calls. Errors are asserted against the
 * {@code application/problem+json} contract (status, code, message, traceId,
 * timestamp).
 * <p>
 * Authentication is currently disabled: every endpoint is open to any caller,
 * so the tests run without tokens or roles and the organizer id is supplied in
 * the request body. The booking rate limit is lowered to 3 per organizer so
 * the 429 path can be exercised quickly; every test uses unique organizer ids
 * so tests do not interfere with each other.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "booking.booking-rate-limit=3")
@AutoConfigureRestTestClient
@Testcontainers
class BookingApiIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    BookingService bookingService;

    @Autowired
    StatisticsService statisticsService;

    @Autowired
    RestTestClient restTestClient;

    // ------------------------------------------------------------------
    // Rooms
    // ------------------------------------------------------------------

    @Test
    void createsRoomAndItIsVisible() {
        ApiClient apiClient = client();

        RoomResponse created = rooms(apiClient).createRoom(
                new CreateRoomRequest().name("Board Room " + UUID.randomUUID()).capacity(12).location("Floor 3"));

        assertThat(created.getId()).isNotNull();
        assertThat(created.getName()).startsWith("Board Room");
        assertThat(created.getCapacity()).isEqualTo(12);
        assertThat(created.getLocation()).isEqualTo("Floor 3");
        assertThat(created.getStatus()).isEqualTo(RoomStatus.ACTIVE);
        assertThat(created.getVersion()).isZero();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();

        RoomResponse fetched = rooms(apiClient).getRoom(created.getId());
        assertThat(fetched.getId()).isEqualTo(created.getId());
        assertThat(fetched.getName()).isEqualTo(created.getName());

        RoomPage page = rooms(apiClient).listRooms(created.getName(), null, null, null, null);
        assertThat(page.getItems()).extracting(RoomResponse::getId).contains(created.getId());
    }

    @Test
    void roomValidationRejectsBlankNameAndNonPositiveCapacity() {
        ApiClient apiClient = client();

        Failure blankName = expectFailure(apiClient, () ->
                rooms(apiClient).createRoom(new CreateRoomRequest().name("   ").capacity(5)));
        assertProblem(blankName, 400, "VALIDATION_FAILED");

        Failure zeroCapacity = expectFailure(apiClient, () ->
                rooms(apiClient).createRoom(new CreateRoomRequest().name("Tiny").capacity(0)));
        assertProblem(zeroCapacity, 400, "VALIDATION_FAILED");

        Failure negativeCapacity = expectFailure(apiClient, () ->
                rooms(apiClient).createRoom(new CreateRoomRequest().name("Tiny").capacity(-1)));
        assertProblem(negativeCapacity, 400, "VALIDATION_FAILED");
    }

    @Test
    void anyCallerCanManageRoomsAndStatistics() {
        // Authentication is disabled: a tokenless client can use every endpoint.
        ApiClient anonymous = client();

        RoomResponse created = rooms(anonymous).createRoom(
                new CreateRoomRequest().name("Open Room " + UUID.randomUUID()).capacity(5).location("Floor 2"));

        RoomResponse updated = rooms(anonymous).updateRoom(created.getId(),
                new UpdateRoomRequest().name("Open Room Renamed").version(0L));
        assertThat(updated.getName()).isEqualTo("Open Room Renamed");

        RoomResponse disabled = rooms(anonymous).disableRoom(created.getId());
        assertThat(disabled.getStatus()).isEqualTo(RoomStatus.DISABLED);

        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        assertThat(statistics(anonymous).getRoomStatistics(created.getId(), day, day)).isEmpty();

        JobRunResponse job = adminApi(anonymous).runStatisticsJob();
        assertThat(job.getAccepted()).isTrue();
        assertThat(job.getMessage()).isNotBlank();
    }

    @Test
    void roomUpdateWithStaleVersionConflicts() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Versioned " + UUID.randomUUID(), 8);
        assertThat(room.getVersion()).isZero();

        RoomResponse updated = rooms(apiClient).updateRoom(room.getId(),
                new UpdateRoomRequest().name("Versioned Renamed").capacity(10).version(0L));
        assertThat(updated.getVersion()).isEqualTo(1L);
        assertThat(updated.getName()).isEqualTo("Versioned Renamed");
        assertThat(updated.getCapacity()).isEqualTo(10);

        Failure stale = expectFailure(apiClient, () ->
                rooms(apiClient).updateRoom(room.getId(), new UpdateRoomRequest().name("Stale").version(0L)));
        assertProblem(stale, 409, "CONCURRENT_MODIFICATION");

        RoomResponse stillEditable = rooms(apiClient).updateRoom(room.getId(),
                new UpdateRoomRequest().location("Floor 9").version(1L));
        assertThat(stillEditable.getVersion()).isEqualTo(2L);
        assertThat(stillEditable.getName()).isEqualTo("Versioned Renamed");
        assertThat(stillEditable.getLocation()).isEqualTo("Floor 9");
    }

    @Test
    void partialRoomUpdateChangesOnlyProvidedFields() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Partial " + UUID.randomUUID(), 8);
        String originalName = room.getName();
        String originalLocation = room.getLocation();

        // Only capacity is provided: name and location must stay unchanged.
        // Capacity 11 stays below the 15 used by the availability test so the
        // shared-database tests do not interfere with each other.
        RoomResponse capacityOnly = rooms(apiClient).updateRoom(room.getId(),
                new UpdateRoomRequest().capacity(11));
        assertThat(capacityOnly.getCapacity()).isEqualTo(11);
        assertThat(capacityOnly.getName()).isEqualTo(originalName);
        assertThat(capacityOnly.getLocation()).isEqualTo(originalLocation);
        assertThat(capacityOnly.getStatus()).isEqualTo(RoomStatus.ACTIVE);
        assertThat(capacityOnly.getVersion()).isEqualTo(1L);

        // Only name is provided: capacity and location must stay unchanged.
        RoomResponse nameOnly = rooms(apiClient).updateRoom(room.getId(),
                new UpdateRoomRequest().name("Partial Renamed"));
        assertThat(nameOnly.getName()).isEqualTo("Partial Renamed");
        assertThat(nameOnly.getCapacity()).isEqualTo(11);
        assertThat(nameOnly.getLocation()).isEqualTo(originalLocation);
        assertThat(nameOnly.getVersion()).isEqualTo(2L);

        // The changes are persisted, not just echoed back.
        RoomResponse fetched = rooms(apiClient).getRoom(room.getId());
        assertThat(fetched.getName()).isEqualTo("Partial Renamed");
        assertThat(fetched.getCapacity()).isEqualTo(11);
        assertThat(fetched.getLocation()).isEqualTo(originalLocation);
    }

    @Test
    void disableIsIdempotentAndPreservesHistory() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Legacy " + UUID.randomUUID(), 6);

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Historic meeting")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        RoomResponse disabledOnce = rooms(apiClient).disableRoom(room.getId());
        assertThat(disabledOnce.getStatus()).isEqualTo(RoomStatus.DISABLED);

        RoomResponse disabledTwice = rooms(apiClient).disableRoom(room.getId());
        assertThat(disabledTwice.getStatus()).isEqualTo(RoomStatus.DISABLED);

        // History is preserved: bookings made before deactivation stay retrievable.
        BookingResponse history = bookings(apiClient).getBooking(booking.getId());
        assertThat(history.getId()).isEqualTo(booking.getId());
        assertThat(history.getStatus()).isEqualTo(BookingStatus.PENDING);

        // The room itself stays visible, flagged DISABLED.
        assertThat(rooms(apiClient).getRoom(room.getId()).getStatus()).isEqualTo(RoomStatus.DISABLED);
        RoomPage page = rooms(apiClient).listRooms(room.getName(), RoomStatus.DISABLED, null, null, null);
        assertThat(page.getItems()).extracting(RoomResponse::getId).contains(room.getId());
    }

    @Test
    void disabledRoomCannotBeBooked() {
        RoomResponse room = createRoom("Locked " + UUID.randomUUID(), 4);
        rooms(client()).disableRoom(room.getId());

        ApiClient apiClient = client();
        Failure rejected = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Should not book")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10))));
        assertProblem(rejected, 409, "BOOKING_CONFLICT");
    }

    @Test
    void listRoomsFiltersByNameStatusAndLocation() {
        ApiClient apiClient = client();
        String marker = UUID.randomUUID().toString();

        RoomResponse active = rooms(apiClient).createRoom(
                new CreateRoomRequest().name("Aurora " + marker).capacity(6).location("Wing A"));
        RoomResponse disabled = rooms(apiClient).createRoom(
                new CreateRoomRequest().name("Aurora " + marker + " old").capacity(8).location("Wing B"));
        rooms(apiClient).disableRoom(disabled.getId());

        RoomPage byName = rooms(apiClient).listRooms("aurora " + marker, null, null, null, null);
        assertThat(byName.getItems()).extracting(RoomResponse::getId)
                .containsExactlyInAnyOrder(active.getId(), disabled.getId());

        RoomPage byStatus = rooms(apiClient).listRooms("aurora " + marker, RoomStatus.DISABLED, null, null, null);
        assertThat(byStatus.getItems()).extracting(RoomResponse::getId).containsExactly(disabled.getId());

        RoomPage byLocation = rooms(apiClient).listRooms(null, null, "wing b", null, null);
        assertThat(byLocation.getItems()).extracting(RoomResponse::getId).contains(disabled.getId());

        RoomPage empty = rooms(apiClient).listRooms(marker + "-missing", null, null, null, null);
        assertThat(empty.getItems()).isEmpty();

        RoomPage firstPage = rooms(apiClient).listRooms("aurora " + marker, null, null, 0, 1);
        assertThat(firstPage.getItems()).hasSize(1);
        assertThat(firstPage.getTotalElements()).isEqualTo(2L);
        assertThat(firstPage.getTotalPages()).isEqualTo(2);
    }

    @Test
    void availableRoomsExcludeBookedDisabledAndSmallRooms() {
        ApiClient apiClient = client();
        RoomResponse small = createRoom("Available Small " + UUID.randomUUID(), 4);
        RoomResponse booked = createRoom("Available Booked " + UUID.randomUUID(), 10);
        RoomResponse disabled = createRoom("Available Disabled " + UUID.randomUUID(), 20);
        RoomResponse fits = createRoom("Available Fits " + UUID.randomUUID(), 30);
        rooms(apiClient).disableRoom(disabled.getId());

        OffsetDateTime startsAt = tomorrowAt(10);
        OffsetDateTime endsAt = tomorrowAt(11);

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(booked.getId()).organizerId("user-" + UUID.randomUUID()).title("Blocks the slot")
                .startsAt(startsAt).endsAt(endsAt));

        List<RoomResponse> available = rooms(apiClient).findAvailableRooms(startsAt, endsAt, 5);
        assertThat(available).extracting(RoomResponse::getId)
                .contains(fits.getId())
                .doesNotContain(booked.getId(), disabled.getId(), small.getId());

        List<RoomResponse> bigOnly = rooms(apiClient).findAvailableRooms(startsAt, endsAt, 15);
        assertThat(bigOnly).extracting(RoomResponse::getId).containsExactly(fits.getId());

        // Cancelling releases the slot again.
        bookings(apiClient).cancelBooking(booking.getId());
        List<RoomResponse> afterCancel = rooms(apiClient).findAvailableRooms(startsAt, endsAt, 1);
        assertThat(afterCancel).extracting(RoomResponse::getId)
                .contains(small.getId(), booked.getId(), fits.getId())
                .doesNotContain(disabled.getId());
    }

    // ------------------------------------------------------------------
    // Bookings
    // ------------------------------------------------------------------

    @Test
    void bookingLifecycleCreateConfirmIdempotent() {
        RoomResponse room = createRoom("Lifecycle " + UUID.randomUUID(), 8);

        String organizerId = "user-" + UUID.randomUUID();
        ApiClient apiClient = client();
        BookingResponse created = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(organizerId).title("Sprint planning")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(11)));

        assertThat(created.getId()).isNotNull();
        assertThat(created.getRoomId()).isEqualTo(room.getId());
        assertThat(created.getOrganizerId()).isEqualTo(organizerId);
        assertThat(created.getTitle()).isEqualTo("Sprint planning");
        assertThat(created.getStatus()).isEqualTo(BookingStatus.PENDING);
        assertThat(created.getVersion()).isZero();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();
        assertThat(created.getConfirmationDeadline()).isNotNull();
        assertThat(created.getConfirmationDeadline().toInstant()).isBefore(created.getStartsAt().toInstant());

        BookingResponse confirmed = bookings(apiClient).confirmBooking(created.getId());
        assertThat(confirmed.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(confirmed.getVersion()).isEqualTo(1L);

        // Re-confirming an already confirmed reservation is idempotent.
        BookingResponse reconfirmed = bookings(apiClient).confirmBooking(created.getId());
        assertThat(reconfirmed.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(reconfirmed.getVersion()).isEqualTo(1L);
    }

    @Test
    void bookingValidationRules() {
        RoomResponse room = createRoom("Validation " + UUID.randomUUID(), 6);
        ApiClient apiClient = client();

        Failure missingOrganizer = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("No organizer")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10))));
        assertProblem(missingOrganizer, 400, "VALIDATION_FAILED");

        Failure zeroLength = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Zero length")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(9))));
        assertProblem(zeroLength, 400, "VALIDATION_FAILED");

        Failure inverted = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Inverted")
                        .startsAt(tomorrowAt(11)).endsAt(tomorrowAt(10))));
        assertProblem(inverted, 400, "VALIDATION_FAILED");

        Failure past = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("In the past")
                        .startsAt(tomorrowAt(9).minusDays(2)).endsAt(tomorrowAt(10).minusDays(2))));
        assertProblem(past, 400, "VALIDATION_FAILED");

        // Nine hours exceeds the 8 hour duration limit.
        Failure tooLong = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Marathon")
                        .startsAt(tomorrowAt(8)).endsAt(tomorrowAt(17))));
        assertProblem(tooLong, 400, "VALIDATION_FAILED");
    }

    @Test
    void overlappingBookingConflicts() {
        RoomResponse room = createRoom("Overlap " + UUID.randomUUID(), 6);
        ApiClient apiClient = client();

        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("First")
                .startsAt(tomorrowAt(10)).endsAt(tomorrowAt(11)));

        Failure overlapping = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Overlaps")
                        .startsAt(tomorrowAt(10, 30)).endsAt(tomorrowAt(12))));
        assertProblem(overlapping, 409, "BOOKING_CONFLICT");

        // Adjacent bookings do not overlap: [10:00, 11:00) and [11:00, 12:00).
        BookingResponse adjacent = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Adjacent")
                .startsAt(tomorrowAt(11)).endsAt(tomorrowAt(12)));
        assertThat(adjacent.getStatus()).isEqualTo(BookingStatus.PENDING);
    }

    /**
     * Concurrency requirement: a plain SELECT-then-INSERT is prohibited, because
     * two concurrent transactions could both see a free slot. Booking creation
     * takes a SELECT ... FOR UPDATE lock on the room row and runs the overlap
     * check inside the same transaction, so two concurrent attempts for the
     * same room are serialized: exactly one succeeds (201), the other fails
     * with 409 Conflict, and exactly one booking row is persisted.
     */
    @Test
    void concurrentBookingAttemptsForSameSlotExactlyOneSucceeds() throws Exception {
        RoomResponse room = createRoom("Concurrent " + UUID.randomUUID(), 6);
        OffsetDateTime startsAt = tomorrowAt(15);
        OffsetDateTime endsAt = tomorrowAt(16);

        int attempts = 2;
        ExecutorService executor = Executors.newFixedThreadPool(attempts);
        try {
            CountDownLatch ready = new CountDownLatch(attempts);
            CountDownLatch release = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                String organizerId = "user-" + UUID.randomUUID();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    release.await();
                    try {
                        return bookings(client()).createBooking(new CreateBookingRequest()
                                .roomId(room.getId()).organizerId(organizerId)
                                .title("Concurrent " + organizerId)
                                .startsAt(startsAt).endsAt(endsAt));
                    } catch (RestClientResponseException ex) {
                        return ex;
                    }
                }));
            }

            // Both threads must be at the barrier before either starts, so the
            // two create requests race against each other, not the test setup.
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            release.countDown();

            int created = 0;
            int conflicts = 0;
            for (Future<Object> future : futures) {
                Object result = future.get(30, TimeUnit.SECONDS);
                if (result instanceof BookingResponse booking) {
                    created++;
                    assertThat(booking.getStatus()).isEqualTo(BookingStatus.PENDING);
                } else if (result instanceof RestClientResponseException ex) {
                    conflicts++;
                    assertThat(ex.getStatusCode().value()).isEqualTo(409);
                } else {
                    throw new AssertionError("Unexpected concurrent create result: " + result);
                }
            }

            // Exactly one succeeds; the loser gets 409 Conflict.
            assertThat(created).as("exactly one concurrent create must succeed").isEqualTo(1);
            assertThat(conflicts).as("exactly one concurrent create must conflict").isEqualTo(1);

            // Exactly one booking row is persisted for the room.
            Integer bookingCount = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM bookings WHERE room_id = ?", Integer.class, room.getId());
            assertThat(bookingCount).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void confirmAfterDeadlineProhibited() {
        RoomResponse room = createRoom("Deadline " + UUID.randomUUID(), 6);
        ApiClient apiClient = client();

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Late confirmation")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        // Simulate the passage of the confirmation deadline directly in the database.
        jdbcTemplate.update("UPDATE bookings SET confirmation_deadline = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)), booking.getId());

        Failure late = expectFailure(apiClient, () ->
                bookings(apiClient).confirmBooking(booking.getId()));
        assertProblem(late, 409, "BOOKING_CONFLICT");
    }

    @Test
    void cancelIsIdempotentAndAnyCallerCanCancel() {
        RoomResponse room = createRoom("Cancel " + UUID.randomUUID(), 6);

        String organizerId = "user-" + UUID.randomUUID();
        ApiClient apiClient = client();
        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(organizerId).title("To be cancelled")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        // Any caller can cancel any reservation; repeating is idempotent.
        BookingResponse cancelled = bookings(client()).cancelBooking(booking.getId());
        assertThat(cancelled.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        BookingResponse cancelledAgain = bookings(client()).cancelBooking(booking.getId());
        assertThat(cancelledAgain.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void expiredBookingReleasesSlot() {
        RoomResponse room = createRoom("Expiry " + UUID.randomUUID(), 6);
        ApiClient apiClient = client();

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Never confirmed")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        // Simulate an unconfirmed booking whose confirmation deadline has passed,
        // then run the expiration sweep.
        jdbcTemplate.update("UPDATE bookings SET confirmation_deadline = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)), booking.getId());
        bookingService.expireOverdue();

        BookingResponse expired = bookings(apiClient).getBooking(booking.getId());
        assertThat(expired.getStatus()).isEqualTo(BookingStatus.EXPIRED);

        // An EXPIRED booking can no longer be cancelled or confirmed.
        Failure cancelExpired = expectFailure(apiClient, () ->
                bookings(apiClient).cancelBooking(booking.getId()));
        assertProblem(cancelExpired, 409, "BOOKING_CONFLICT");

        // The slot is released: the same interval can be booked again.
        BookingResponse rebooked = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Slot released")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        assertThat(rebooked.getStatus()).isEqualTo(BookingStatus.PENDING);
    }

    @Test
    void searchBookingsWithFilters() {
        RoomResponse room = createRoom("Search " + UUID.randomUUID(), 8);
        ApiClient apiClient = client();

        String firstId = "user-" + UUID.randomUUID();
        BookingResponse confirmedBooking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(firstId).title("Confirmed one")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        bookings(apiClient).confirmBooking(confirmedBooking.getId());
        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(firstId).title("Pending one")
                .startsAt(tomorrowAt(11)).endsAt(tomorrowAt(12)));

        String secondId = "user-" + UUID.randomUUID();
        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(secondId).title("Someone else's")
                .startsAt(tomorrowAt(13)).endsAt(tomorrowAt(14)));

        // All bookings for the room are visible to any caller.
        BookingPage all = bookings(apiClient).searchBookings(room.getId(), null, null, null, null, null);
        assertThat(all.getItems()).hasSize(3);
        assertThat(all.getItems()).extracting(BookingResponse::getOrganizerId)
                .containsExactlyInAnyOrder(firstId, firstId, secondId);

        BookingPage confirmedOnly =
                bookings(apiClient).searchBookings(room.getId(), BookingStatus.CONFIRMED, null, null, null, null);
        assertThat(confirmedOnly.getItems()).extracting(BookingResponse::getId)
                .containsExactly(confirmedBooking.getId());

        assertThat(bookings(apiClient)
                .searchBookings(room.getId(), BookingStatus.CANCELLED, null, null, null, null).getItems()).isEmpty();
    }

    @Test
    void nonUtcOffsetIsAcceptedAndStoredAsUtc() {
        RoomResponse room = createRoom("Timezone " + UUID.randomUUID(), 4);
        ApiClient apiClient = client();

        OffsetDateTime start = tomorrowAt(14).withOffsetSameInstant(ZoneOffset.of("+02:00"));
        OffsetDateTime end = tomorrowAt(15).withOffsetSameInstant(ZoneOffset.of("+02:00"));

        BookingResponse created = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Offset +02:00")
                .startsAt(start).endsAt(end));

        // The same instants come back, normalized to UTC by the server.
        assertThat(created.getStartsAt().toInstant()).isEqualTo(start.toInstant());
        assertThat(created.getEndsAt().toInstant()).isEqualTo(end.toInstant());
        assertThat(created.getStartsAt().getOffset()).isEqualTo(ZoneOffset.UTC);

        BookingResponse fetched = bookings(apiClient).getBooking(created.getId());
        assertThat(fetched.getStartsAt().toInstant()).isEqualTo(start.toInstant());
        assertThat(fetched.getEndsAt().toInstant()).isEqualTo(end.toInstant());
    }

    @Test
    void rateLimitRejectsExcessiveBookingCreation() {
        RoomResponse room = createRoom("Rate limit " + UUID.randomUUID(), 10);
        ApiClient apiClient = client();
        String organizerId = "user-" + UUID.randomUUID();

        for (int i = 0; i < 3; i++) {
            bookings(apiClient).createBooking(new CreateBookingRequest()
                    .roomId(room.getId()).organizerId(organizerId).title("Slot " + i)
                    .startsAt(tomorrowAt(9 + i)).endsAt(tomorrowAt(10 + i)));
        }

        Failure limited = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId(organizerId).title("One too many")
                        .startsAt(tomorrowAt(12)).endsAt(tomorrowAt(13))));
        assertProblem(limited, 429, "RATE_LIMITED");
    }

    // ------------------------------------------------------------------
    // Statistics
    // ------------------------------------------------------------------

    @Test
    void statisticsJobAndAggregation() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Stats job " + UUID.randomUUID(), 8);

        OffsetDateTime startsAt = Instant.now().plus(30, ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        OffsetDateTime endsAt = Instant.now().plus(150, ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Statistics source")
                .startsAt(startsAt).endsAt(endsAt));
        bookings(apiClient).confirmBooking(booking.getId());

        // Manual job run is accepted for execution.
        JobRunResponse job = adminApi(apiClient).runStatisticsJob();
        assertThat(job.getAccepted()).isTrue();
        assertThat(job.getMessage()).isNotBlank();

        // The scheduled job window covers [today-30, today]; recalculate the
        // booking's days deterministically so the assertion is time-of-day safe.
        LocalDate fromDay = startsAt.toLocalDate();
        LocalDate toDay = endsAt.toLocalDate();
        statisticsService.recalculate(room.getId(), fromDay, toDay);

        List<RoomStatisticsEntry> stats = statistics(apiClient).getRoomStatistics(room.getId(), fromDay, toDay);
        assertThat(stats).isNotEmpty();
        assertThat(stats).allSatisfy(entry -> assertThat(entry.getRoomId()).isEqualTo(room.getId()));
        assertThat(stats.stream().mapToLong(RoomStatisticsEntry::getConfirmedCount).sum()).isEqualTo(1L);
        assertThat(stats.stream().mapToLong(RoomStatisticsEntry::getOccupiedSeconds).sum()).isEqualTo(7200L);

        Failure missing = expectFailure(apiClient, () ->
                statistics(apiClient).getRoomStatistics(UUID.randomUUID(), fromDay, toDay));
        assertProblem(missing, 404, "NOT_FOUND");
    }

    @Test
    void availableRoomsWithoutCapacityParamReturnsAllSizes() {
        // Regression: capacity is optional in the contract; a missing value
        // must not unbox to a NullPointerException (500).
        ApiClient apiClient = client();
        RoomResponse tiny = createRoom("No-cap tiny " + UUID.randomUUID(), 2);
        RoomResponse big = createRoom("No-cap big " + UUID.randomUUID(), 25);

        List<RoomResponse> available = rooms(apiClient).findAvailableRooms(tomorrowAt(10), tomorrowAt(11), null);
        assertThat(available).extracting(RoomResponse::getId).contains(tiny.getId(), big.getId());
    }

    @Test
    void bookingForMissingRoomAndMissingBookingReturn404() {
        ApiClient apiClient = client();

        Failure missingRoom = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(UUID.randomUUID()).organizerId("user-" + UUID.randomUUID()).title("Ghost room")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10))));
        assertProblem(missingRoom, 404, "NOT_FOUND");

        UUID ghost = UUID.randomUUID();
        Failure confirmMissing = expectFailure(apiClient, () -> bookings(apiClient).confirmBooking(ghost));
        assertProblem(confirmMissing, 404, "NOT_FOUND");

        Failure cancelMissing = expectFailure(apiClient, () -> bookings(apiClient).cancelBooking(ghost));
        assertProblem(cancelMissing, 404, "NOT_FOUND");
    }

    @Test
    void searchBookingsWithDateFilters() {
        RoomResponse room = createRoom("Search dates " + UUID.randomUUID(), 8);
        ApiClient apiClient = client();

        BookingResponse early = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Early")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        BookingResponse late = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Late")
                .startsAt(tomorrowAt(15)).endsAt(tomorrowAt(16)));

        // from/to filter on startsAt.
        BookingPage onlyLate = bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(14), tomorrowAt(17), null, null);
        assertThat(onlyLate.getItems()).extracting(BookingResponse::getId).containsExactly(late.getId());

        BookingPage onlyEarly = bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(8), tomorrowAt(11), null, null);
        assertThat(onlyEarly.getItems()).extracting(BookingResponse::getId).containsExactly(early.getId());

        // A window that contains neither booking.
        assertThat(bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(12), tomorrowAt(13), null, null).getItems()).isEmpty();
    }

    @Test
    void paginationBoundsAreEnforced() {
        RoomResponse room = createRoom("Paging " + UUID.randomUUID(), 8);
        ApiClient apiClient = client();

        // size=0 violates the contract (size minimum is 1) -> 400 from the
        // built-in method validation, mapped to the problem+json contract.
        Failure zeroSize = expectFailure(apiClient, () ->
                bookings(apiClient).searchBookings(room.getId(), null, null, null, null, 0));
        assertProblem(zeroSize, 400, "VALIDATION_FAILED");

        // size=150 passes the contract maximum (200) but the service clamps
        // the effective page size to 100.
        BookingPage clamped = bookings(apiClient).searchBookings(room.getId(), null, null, null, null, 150);
        assertThat(clamped.getSize()).isEqualTo(100);
    }

    @Test
    void statisticsInvertedRangeRejected() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Stats range " + UUID.randomUUID(), 6);

        // from/to are required by the contract, so the generated client refuses
        // to send a call without them; the service-level default window
        // ([today-30, today]) is only reachable through internal service calls.
        // from after to -> 400.
        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        Failure inverted = expectFailure(apiClient, () ->
                statistics(apiClient).getRoomStatistics(room.getId(), day.plusDays(2), day));
        assertProblem(inverted, 400, "VALIDATION_FAILED");
    }

    @Test
    void confirmingCancelledBookingConflicts() {
        RoomResponse room = createRoom("Cancelled confirm " + UUID.randomUUID(), 6);
        ApiClient apiClient = client();

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Cancel then confirm")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        bookings(apiClient).cancelBooking(booking.getId());

        Failure conflict = expectFailure(apiClient, () -> bookings(apiClient).confirmBooking(booking.getId()));
        assertProblem(conflict, 409, "BOOKING_CONFLICT");
    }

    /**
     * Raw HTTP checks for the framework-level error handlers that the generated
     * client cannot trigger: malformed JSON bodies, malformed path variables
     * and unknown paths must all return the problem+json contract.
     */
    @Test
    void malformedJsonBadUuidAndUnknownPathAreHandled() {
        // Malformed JSON body -> 400 (HttpMessageNotReadableException).
        restTestClient.post().uri("/api/v1/bookings")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{not valid json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.traceId").isNotEmpty();

        // Malformed UUID path variable -> 400 (MethodArgumentTypeMismatchException).
        restTestClient.get().uri("/api/v1/rooms/not-a-uuid")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED");

        // Unknown path -> 404 (NoResourceFoundException).
        restTestClient.get().uri("/api/v1/definitely-not-a-path")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    void auditTrailRecordsBusinessActions() {
        ApiClient apiClient = client();
        RoomResponse room = rooms(apiClient).createRoom(
                new CreateRoomRequest().name("Audited " + UUID.randomUUID()).capacity(5).location("Floor 1"));
        String organizerId = "user-" + UUID.randomUUID();
        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId(organizerId).title("Audited meeting")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        bookings(apiClient).confirmBooking(booking.getId());
        bookings(apiClient).cancelBooking(booking.getId());

        List<String> roomActions = jdbcTemplate.queryForList(
                "SELECT action FROM audit_log WHERE entity_id = ?", String.class, room.getId().toString());
        assertThat(roomActions).containsExactly("ROOM_CREATED");

        List<String> bookingActions = jdbcTemplate.queryForList(
                "SELECT action FROM audit_log WHERE entity_id = ?", String.class, booking.getId().toString());
        assertThat(bookingActions).containsExactlyInAnyOrder(
                "BOOKING_CREATED", "BOOKING_CONFIRMED", "BOOKING_CANCELLED");

        String actor = jdbcTemplate.queryForObject(
                "SELECT actor_id FROM audit_log WHERE entity_id = ? AND action = 'BOOKING_CREATED'",
                String.class, booking.getId().toString());
        assertThat(actor).isEqualTo(organizerId);
    }

    /**
     * Rollback requirement: when a booking attempt fails, no partial business
     * change remains - exactly one booking row exists and the failed creation
     * wrote no audit entry.
     */
    @Test
    void failedOverlappingCreationLeavesNoPartialState() {
        ApiClient apiClient = client();
        RoomResponse room = createRoom("Rollback " + UUID.randomUUID(), 6);
        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Original")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        Failure conflict = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).organizerId("user-" + UUID.randomUUID()).title("Conflicting")
                        .startsAt(tomorrowAt(9, 30)).endsAt(tomorrowAt(11))));
        assertProblem(conflict, 409, "BOOKING_CONFLICT");

        Integer bookingCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bookings WHERE room_id = ?", Integer.class, room.getId());
        assertThat(bookingCount).isEqualTo(1);

        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_log WHERE entity_id = ?", Integer.class, room.getId().toString());
        assertThat(auditRows).isEqualTo(1); // only ROOM_CREATED; the failed create wrote nothing
    }

    // ------------------------------------------------------------------
    // Not found
    // ------------------------------------------------------------------

    @Test
    void notFoundForMissingResources() {
        ApiClient apiClient = client();

        Failure room = expectFailure(apiClient, () -> rooms(apiClient).getRoom(UUID.randomUUID()));
        assertProblem(room, 404, "NOT_FOUND");

        Failure booking = expectFailure(apiClient, () -> bookings(apiClient).getBooking(UUID.randomUUID()));
        assertProblem(booking, 404, "NOT_FOUND");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private ApiClient client() {
        ApiClient apiClient = new ApiClient();
        apiClient.setBasePath("http://localhost:" + port);
        return apiClient;
    }

    private RoomsApi rooms(ApiClient apiClient) {
        return new RoomsApi(apiClient);
    }

    private BookingsApi bookings(ApiClient apiClient) {
        return new BookingsApi(apiClient);
    }

    private StatisticsApi statistics(ApiClient apiClient) {
        return new StatisticsApi(apiClient);
    }

    private AdminApi adminApi(ApiClient apiClient) {
        return new AdminApi(apiClient);
    }

    private RoomResponse createRoom(String name, int capacity) {
        return rooms(client()).createRoom(
                new CreateRoomRequest().name(name).capacity(capacity).location("Floor 1"));
    }

    private static OffsetDateTime tomorrowAt(int hour) {
        return tomorrowAt(hour, 0);
    }

    private static OffsetDateTime tomorrowAt(int hour, int minute) {
        return LocalDate.now(ZoneOffset.UTC).plusDays(1).atTime(hour, minute).atOffset(ZoneOffset.UTC);
    }

    private record Failure(RestClientResponseException ex, ApiClient apiClient) {
    }

    private Failure expectFailure(ApiClient apiClient, Runnable call) {
        try {
            call.run();
        } catch (RestClientResponseException ex) {
            return new Failure(ex, apiClient);
        }
        throw new AssertionError("Expected the API call to fail with an HTTP error, but it succeeded");
    }

    /**
     * Asserts the {@code application/problem+json} error contract: HTTP status,
     * Content-Type, and the problem fields (status, code, message, traceId,
     * timestamp).
     */
    private void assertProblem(Failure failure, int expectedStatus, String expectedCode) {
        assertThat(failure.ex().getStatusCode().value()).isEqualTo(expectedStatus);
        MediaType contentType = failure.ex().getResponseHeaders().getContentType();
        assertThat(contentType).isNotNull();
        assertThat(contentType.isCompatibleWith(MediaType.parseMediaType("application/problem+json")))
                .as("errors must be formatted as application/problem+json")
                .isTrue();

        Problem problem;
        try {
            problem = failure.apiClient().getObjectMapper()
                    .readValue(failure.ex().getResponseBodyAsString(), Problem.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Error body is not a valid Problem: " + failure.ex().getResponseBodyAsString(), e);
        }
        assertThat(problem.getStatus()).isEqualTo(expectedStatus);
        assertThat(problem.getCode()).isEqualTo(expectedCode);
        assertThat(problem.getMessage()).isNotBlank();
        assertThat(problem.getTraceId()).isNotBlank();
        assertThat(problem.getTimestamp()).isNotNull();
    }
}
