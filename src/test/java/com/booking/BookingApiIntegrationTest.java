package com.booking;

import dasniko.testcontainers.keycloak.KeycloakContainer;
import com.booking.aspect.LoggingAspect;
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
import org.slf4j.LoggerFactory;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 * Authentication (spec section 8): a Keycloak Testcontainer provides the
 * realm from src/main/resources/keycloak/booking-realm.json with the roles
 * USER, ADMIN, ANALYST, OPERATOR and the test users alice/bob (USER), admin
 * (ADMIN+USER), analyst (ANALYST), operator (OPERATOR). Tokens are fetched
 * (ADMIN+USER), analyst (ANALYST), operator (OPERATOR). Tokens are fetched
 * via the OAuth2 password grant against the booking-api client and sent as
 * bearer tokens; the JWT subject is the organizer identity. Tests cover the
 * mandatory authorization matrix: no token 401, foreign booking 404,
 * role-gated rooms/statistics/admin endpoints and ADMIN cancel-any.
 * The booking rate limit is kept at the default 20 per organizer; the 429
 * path is exercised by its dedicated test, which resets the organizer's
 * bookings first so other tests cannot exhaust the window.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Testcontainers
class BookingApiIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.3")
            .withContextPath("/auth")
            .withRealmImportFile("keycloak/booking-realm.json");

    /**
     * Feeds the resource server configuration (spec section 8: issuer URI and
     * audience are environment-driven). The Keycloak container is started by
     * the @Testcontainers extension before this callback runs.
     */
    @org.springframework.test.context.DynamicPropertySource
    static void securityProperties(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("security.oauth2.issuer-uri", () -> KEYCLOAK.getAuthServerUrl() + "/realms/booking");
        registry.add("security.oauth2.audience", () -> "booking-api");
    }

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

    /** Password-grant tokens cached per test user - Keycloak issues valid JWTs for an hour. */
    static final Map<String, String> TOKEN_CACHE = new ConcurrentHashMap<>();

    /**
     * JWT makes the organizer identity stable across tests (alice, bob), so
     * their sliding rate-limit window is shared by the whole class. Reset it
     * before every test; the dedicated 429 test manages its own budget.
     */
    @org.junit.jupiter.api.BeforeEach
    void resetRateLimitWindows() {
        jdbcTemplate.update("DELETE FROM bookings WHERE organizer_id IN ('alice', 'bob')");
    }

    // ------------------------------------------------------------------
    // Security: the mandatory authorization matrix (spec section 8)
    // ------------------------------------------------------------------

    @Test
    void requestWithoutTokenIsUnauthorized401() {
        // No token at all -> 401 as problem+json, business data is not revealed.
        ApiClient anonymous = clientWithoutToken();
        Failure noToken = expectFailure(anonymous, () ->
                bookings(anonymous).searchBookings(null, null, null, null, null, null, null));
        assertProblem(noToken, 401, "UNAUTHORIZED");
    }

    @Test
    void invalidTokenIsUnauthorized401() {
        ApiClient invalid = clientWithoutToken();
        invalid.setBearerToken("not-a-real-jwt");
        Failure badToken = expectFailure(invalid, () ->
                bookings(invalid).searchBookings(null, null, null, null, null, null, null));
        assertProblem(badToken, 401, "UNAUTHORIZED");
    }

    @Test
    void forgedTokenIsUnauthorized401() {
        // A well-formed, unexpired token with a fake signature -> 401. Expiry
        // and issuer validation are covered by SecurityConfigTest.
        ApiClient foreignIssuer = clientWithoutToken();
        foreignIssuer.setBearerToken(forgedTokenWithForeignIssuer());
        Failure forged = expectFailure(foreignIssuer, () ->
                bookings(foreignIssuer).searchBookings(null, null, null, null, null, null, null));
        assertProblem(forged, 401, "UNAUTHORIZED");
    }

    @Test
    void validTokenWithoutRoleCanAccessOwnBookingEndpoints() {
        // alice (USER) may create/confirm/cancel her own bookings: 2xx.
        ApiClient alice = client("alice");
        RoomResponse room = adminCreatesRoom("Open " + UUID.randomUUID(), 4);
        BookingResponse booking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Alice meeting")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        assertThat(booking.getOrganizerId()).isEqualTo("alice");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.PENDING);
    }

    @Test
    void userCannotReadConfirmOrCancelForeignBooking() {
        ApiClient alice = client("alice");
        ApiClient bob = client("bob");
        RoomResponse room = adminCreatesRoom("Ownership " + UUID.randomUUID(), 6);

        BookingResponse created = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Alice private")
                .startsAt(tomorrowAt(12)).endsAt(tomorrowAt(13)));

        // bob cannot read, confirm or cancel alice's booking - agreed 404.
        Failure foreignGet = expectFailure(bob, () -> bookings(bob).getBooking(created.getId()));
        assertProblem(foreignGet, 404, "NOT_FOUND");
        Failure foreignConfirm = expectFailure(bob, () -> bookings(bob).confirmBooking(created.getId()));
        assertProblem(foreignConfirm, 404, "NOT_FOUND");
        Failure foreignCancel = expectFailure(bob, () -> bookings(bob).cancelBooking(created.getId()));
        assertProblem(foreignCancel, 404, "NOT_FOUND");

        // The booking is untouched by all failed attempts.
        BookingResponse untouched = bookings(alice).getBooking(created.getId());
        assertThat(untouched.getStatus()).isEqualTo(BookingStatus.PENDING);
    }

    @Test
    void adminCanReadAndCancelAnyBookingButNotConfirmForeign() {
        ApiClient alice = client("alice");
        ApiClient admin = client("admin");
        RoomResponse room = adminCreatesRoom("Admin powers " + UUID.randomUUID(), 6);

        BookingResponse created = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Alice for admin")
                .startsAt(tomorrowAt(14)).endsAt(tomorrowAt(15)));

        // ADMIN sees any booking (spec section 8).
        BookingResponse seen = bookings(admin).getBooking(created.getId());
        assertThat(seen.getId()).isEqualTo(created.getId());

        // ... and cancels any booking (spec section 3.2: "the administrator — any booking").
        BookingResponse cancelled = bookings(admin).cancelBooking(created.getId());
        assertThat(cancelled.getStatus()).isEqualTo(BookingStatus.CANCELLED);

        // ... but confirmation stays organizer-only ("confirm one's own booking").
        ApiClient bob = client("bob");
        BookingResponse bobBooking = bookings(bob).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Bob pending")
                .startsAt(tomorrowAt(16)).endsAt(tomorrowAt(17)));
        Failure adminConfirmForeign = expectFailure(admin, () ->
                bookings(admin).confirmBooking(bobBooking.getId()));
        assertProblem(adminConfirmForeign, 404, "NOT_FOUND");
    }

    @Test
    void roomManagementIsAdminOnly() {
        ApiClient alice = client("alice");

        Failure createRoom = expectFailure(alice, () ->
                rooms(alice).createRoom(new CreateRoomRequest().name("Sneaky " + UUID.randomUUID()).capacity(5)));
        assertProblem(createRoom, 403, "FORBIDDEN");

        RoomResponse room = adminCreatesRoom("Guarded " + UUID.randomUUID(), 6);

        Failure updateRoom = expectFailure(alice, () ->
                rooms(alice).updateRoom(room.getId(), new UpdateRoomRequest().name("Sneaky update")));
        assertProblem(updateRoom, 403, "FORBIDDEN");

        Failure disableRoom = expectFailure(alice, () -> rooms(alice).disableRoom(room.getId()));
        assertProblem(disableRoom, 403, "FORBIDDEN");

        // Viewing rooms and availability is open to any authenticated caller.
        assertThat(rooms(alice).getRoom(room.getId()).getId()).isEqualTo(room.getId());
        assertThat(rooms(alice).findAvailableRooms(tomorrowAt(10), tomorrowAt(11), null))
                .extracting(RoomResponse::getId)
                .contains(room.getId());
    }

    @Test
    void statisticsAreAdminOrAnalystOnly() {
        ApiClient alice = client("alice");
        ApiClient analyst = client("analyst");
        LocalDate day = LocalDate.now(ZoneOffset.UTC);

        Failure userStats = expectFailure(alice, () ->
                statistics(alice).getRoomStatistics(UUID.randomUUID(), day, day));
        assertProblem(userStats, 403, "FORBIDDEN");

        RoomResponse room = adminCreatesRoom("Stats role " + UUID.randomUUID(), 5);
        assertThat(statistics(analyst).getRoomStatistics(room.getId(), day, day)).isEmpty();
    }

    @Test
    void adminJobsAreAdminOnly() {
        ApiClient alice = client("alice");
        ApiClient admin = client("admin");

        Failure userJob = expectFailure(alice, () -> adminApi(alice).runStatisticsJob());
        assertProblem(userJob, 403, "FORBIDDEN");

        JobRunResponse job = adminApi(admin).runStatisticsJob();
        assertThat(job.getAccepted()).isTrue();
    }

    @Test
    void operatorCannotManageRoomsCreateBookingsOrReadStatistics() {
        ApiClient operator = client("operator");
        RoomResponse room = adminCreatesRoom("Operator " + UUID.randomUUID(), 6);
        LocalDate day = LocalDate.now(ZoneOffset.UTC);

        assertProblem(expectFailure(operator, () -> rooms(operator).createRoom(
                new CreateRoomRequest().name("Operator room").capacity(5))), 403, "FORBIDDEN");
        assertProblem(expectFailure(operator, () -> rooms(operator).updateRoom(room.getId(),
                new UpdateRoomRequest().capacity(7))), 403, "FORBIDDEN");
        assertProblem(expectFailure(operator, () -> rooms(operator).disableRoom(room.getId())), 403, "FORBIDDEN");
        assertProblem(expectFailure(operator, () -> bookings(operator).createBooking(
                new CreateBookingRequest().roomId(room.getId()).title("Operator meeting")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)))), 403, "FORBIDDEN");
        assertProblem(expectFailure(operator, () ->
                statistics(operator).getRoomStatistics(room.getId(), day, day)), 403, "FORBIDDEN");
        assertProblem(expectFailure(operator, () -> adminApi(operator).runStatisticsJob()), 403, "FORBIDDEN");
    }

    @Test
    void debugAuthoritiesRequiresTokenAndReportsTheCaller() {
        restTestClient.get().uri("/debug/authorities")
                .exchange()
                .expectStatus().isUnauthorized();

        restTestClient.get().uri("/debug/authorities")
                .header("Authorization", "Bearer " + token("analyst"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.username").isEqualTo("analyst")
                .jsonPath("$.authenticated").isEqualTo(true)
                .jsonPath("$.authorities[?(@.authority == 'ROLE_ANALYST')]").isNotEmpty()
                .jsonPath("$.authorities[?(@.authority == 'ROLE_ADMIN')]").isEmpty();
    }

    @Test
    void actuatorHealthIsOpenButPrometheusIsAdminOnly() {
        // health is open for readiness/liveness probes (spec section 8).
        restTestClient.get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk();

        // everything else under actuator needs ADMIN.
        ApiClient alice = client("alice");
        restTestClient.get().uri("/actuator/metrics")
                .header("Authorization", "Bearer " + token("alice"))
                .exchange()
                .expectStatus().isForbidden();

        ApiClient admin = client("admin");
        restTestClient.get().uri("/actuator/metrics")
                .header("Authorization", "Bearer " + token("admin"))
                .exchange()
                .expectStatus().isOk();
    }

    // ------------------------------------------------------------------
    // Rooms
    // ------------------------------------------------------------------

    @Test
    void createsRoomAndItIsVisible() {
        ApiClient apiClient = client("admin");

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

        RoomResponse fetched = rooms(client("alice")).getRoom(created.getId());
        assertThat(fetched.getId()).isEqualTo(created.getId());
        assertThat(fetched.getName()).isEqualTo(created.getName());

        RoomPage page = rooms(apiClient).listRooms(created.getName(), null, null, null, null);
        assertThat(page.getItems()).extracting(RoomResponse::getId).contains(created.getId());
    }

    @Test
    void roomValidationRejectsBlankNameAndNonPositiveCapacity() {
        ApiClient apiClient = client("admin");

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
    void adminCanManageRoomsAndRunJobs() {
        ApiClient admin = client("admin");

        RoomResponse created = rooms(admin).createRoom(
                new CreateRoomRequest().name("Open Room " + UUID.randomUUID()).capacity(5).location("Floor 2"));

        RoomResponse updated = rooms(admin).updateRoom(created.getId(),
                new UpdateRoomRequest().name("Open Room Renamed").version(0L));
        assertThat(updated.getName()).isEqualTo("Open Room Renamed");

        RoomResponse disabled = rooms(admin).disableRoom(created.getId());
        assertThat(disabled.getStatus()).isEqualTo(RoomStatus.DISABLED);

        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        assertThat(statistics(admin).getRoomStatistics(created.getId(), day, day)).isEmpty();

        JobRunResponse job = adminApi(admin).runStatisticsJob();
        assertThat(job.getAccepted()).isTrue();
        assertThat(job.getMessage()).isNotBlank();
    }

    @Test
    void roomUpdateWithStaleVersionConflicts() {
        ApiClient apiClient = client("admin");
        RoomResponse room = adminCreatesRoom("Versioned " + UUID.randomUUID(), 8);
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
        ApiClient apiClient = client("admin");
        RoomResponse room = adminCreatesRoom("Partial " + UUID.randomUUID(), 8);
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
        ApiClient apiClient = client("admin");
        RoomResponse room = adminCreatesRoom("Legacy " + UUID.randomUUID(), 6);

        ApiClient alice = client("alice");
        BookingResponse booking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Historic meeting")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        RoomResponse disabledOnce = rooms(apiClient).disableRoom(room.getId());
        assertThat(disabledOnce.getStatus()).isEqualTo(RoomStatus.DISABLED);

        RoomResponse disabledTwice = rooms(apiClient).disableRoom(room.getId());
        assertThat(disabledTwice.getStatus()).isEqualTo(RoomStatus.DISABLED);

        // History is preserved: bookings made before deactivation stay
        // retrievable by their organizer.
        BookingResponse history = bookings(alice).getBooking(booking.getId());
        assertThat(history.getId()).isEqualTo(booking.getId());
        assertThat(history.getStatus()).isEqualTo(BookingStatus.PENDING);

        // The room itself stays visible, flagged DISABLED.
        assertThat(rooms(apiClient).getRoom(room.getId()).getStatus()).isEqualTo(RoomStatus.DISABLED);
        RoomPage page = rooms(apiClient).listRooms(room.getName(), RoomStatus.DISABLED, null, null, null);
        assertThat(page.getItems()).extracting(RoomResponse::getId).contains(room.getId());
    }

    @Test
    void disabledRoomCannotBeBooked() {
        RoomResponse room = adminCreatesRoom("Locked " + UUID.randomUUID(), 4);
        rooms(client("admin")).disableRoom(room.getId());

        ApiClient apiClient = client("alice");
        Failure rejected = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Should not book")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10))));
        assertProblem(rejected, 409, "BOOKING_CONFLICT");
    }

    @Test
    void listRoomsFiltersByNameStatusAndLocation() {
        ApiClient apiClient = client("admin");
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
        ApiClient apiClient = client("admin");
        RoomResponse small = adminCreatesRoom("Available Small " + UUID.randomUUID(), 4);
        RoomResponse booked = adminCreatesRoom("Available Booked " + UUID.randomUUID(), 10);
        RoomResponse disabled = adminCreatesRoom("Available Disabled " + UUID.randomUUID(), 20);
        RoomResponse fits = adminCreatesRoom("Available Fits " + UUID.randomUUID(), 30);
        rooms(apiClient).disableRoom(disabled.getId());

        OffsetDateTime startsAt = tomorrowAt(10);
        OffsetDateTime endsAt = tomorrowAt(11);

        ApiClient alice = client("alice");
        BookingResponse booking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(booked.getId()).title("Blocks the slot")
                .startsAt(startsAt).endsAt(endsAt));

        List<RoomResponse> available = rooms(apiClient).findAvailableRooms(startsAt, endsAt, 5);
        assertThat(available).extracting(RoomResponse::getId)
                .contains(fits.getId())
                .doesNotContain(booked.getId(), disabled.getId(), small.getId());

        List<RoomResponse> bigOnly = rooms(apiClient).findAvailableRooms(startsAt, endsAt, 15);
        assertThat(bigOnly).extracting(RoomResponse::getId).containsExactly(fits.getId());

        // Cancelling by the organizer releases the slot again.
        bookings(alice).cancelBooking(booking.getId());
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
        RoomResponse room = adminCreatesRoom("Lifecycle " + UUID.randomUUID(), 8);

        ApiClient alice = client("alice");
        BookingResponse created = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Sprint planning")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(11)));

        assertThat(created.getId()).isNotNull();
        assertThat(created.getRoomId()).isEqualTo(room.getId());
        // The organizer is the JWT subject - alice cannot spoof another organizer.
        assertThat(created.getOrganizerId()).isEqualTo("alice");
        assertThat(created.getTitle()).isEqualTo("Sprint planning");
        assertThat(created.getStatus()).isEqualTo(BookingStatus.PENDING);
        assertThat(created.getVersion()).isZero();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();
        assertThat(created.getConfirmationDeadline()).isNotNull();
        assertThat(created.getConfirmationDeadline().toInstant()).isBefore(created.getStartsAt().toInstant());

        BookingResponse confirmed = bookings(alice).confirmBooking(created.getId());
        assertThat(confirmed.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(confirmed.getVersion()).isEqualTo(1L);

        // Re-confirming an already confirmed reservation is idempotent.
        BookingResponse reconfirmed = bookings(alice).confirmBooking(created.getId());
        assertThat(reconfirmed.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(reconfirmed.getVersion()).isEqualTo(1L);
    }

    @Test
    void bookingValidationRules() {
        RoomResponse room = adminCreatesRoom("Validation " + UUID.randomUUID(), 6);
        ApiClient apiClient = client("alice");

        Failure zeroLength = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Zero length")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(9))));
        assertProblem(zeroLength, 400, "VALIDATION_FAILED");

        Failure inverted = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Inverted")
                        .startsAt(tomorrowAt(11)).endsAt(tomorrowAt(10))));
        assertProblem(inverted, 400, "VALIDATION_FAILED");

        Failure past = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("In the past")
                        .startsAt(tomorrowAt(9).minusDays(2)).endsAt(tomorrowAt(10).minusDays(2))));
        assertProblem(past, 400, "VALIDATION_FAILED");

        // Nine hours exceeds the 8 hour duration limit.
        Failure tooLong = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Marathon")
                        .startsAt(tomorrowAt(8)).endsAt(tomorrowAt(17))));
        assertProblem(tooLong, 400, "VALIDATION_FAILED");
    }

    @Test
    void overlappingBookingConflicts() {
        RoomResponse room = adminCreatesRoom("Overlap " + UUID.randomUUID(), 6);
        ApiClient apiClient = client("alice");

        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("First")
                .startsAt(tomorrowAt(10)).endsAt(tomorrowAt(11)));

        Failure overlapping = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Overlaps")
                        .startsAt(tomorrowAt(10, 30)).endsAt(tomorrowAt(12))));
        assertProblem(overlapping, 409, "BOOKING_CONFLICT");

        // Adjacent bookings do not overlap: [10:00, 11:00) and [11:00, 12:00).
        BookingResponse adjacent = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Adjacent")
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
        RoomResponse room = adminCreatesRoom("Concurrent " + UUID.randomUUID(), 6);
        OffsetDateTime startsAt = tomorrowAt(15);
        OffsetDateTime endsAt = tomorrowAt(16);

        int attempts = 2;
        ExecutorService executor = Executors.newFixedThreadPool(attempts);
        try {
            CountDownLatch ready = new CountDownLatch(attempts);
            CountDownLatch release = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                String username = i == 0 ? "alice" : "bob";
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    release.await();
                    try {
                        return bookings(client(username)).createBooking(new CreateBookingRequest()
                                .roomId(room.getId())
                                .title("Concurrent " + username)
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
        RoomResponse room = adminCreatesRoom("Deadline " + UUID.randomUUID(), 6);
        ApiClient apiClient = client("alice");

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Late confirmation")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        // Simulate the passage of the confirmation deadline directly in the database.
        jdbcTemplate.update("UPDATE bookings SET confirmation_deadline = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)), booking.getId());

        Failure late = expectFailure(apiClient, () -> bookings(apiClient).confirmBooking(booking.getId()));
        assertProblem(late, 409, "BOOKING_CONFLICT");
    }

    @Test
    void onlyTheOrganizerCanCancel() {
        RoomResponse room = adminCreatesRoom("Cancel owner " + UUID.randomUUID(), 6);

        ApiClient alice = client("alice");
        ApiClient bob = client("bob");
        BookingResponse booking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("To be cancelled")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        // A foreign USER cannot cancel someone else's reservation (agreed 404).
        Failure foreign = expectFailure(bob, () -> bookings(bob).cancelBooking(booking.getId()));
        assertProblem(foreign, 404, "NOT_FOUND");

        // The organizer cancels their own reservation; repeating is idempotent.
        BookingResponse cancelled = bookings(alice).cancelBooking(booking.getId());
        assertThat(cancelled.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        BookingResponse cancelledAgain = bookings(alice).cancelBooking(booking.getId());
        assertThat(cancelledAgain.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void expiredBookingReleasesSlot() {
        RoomResponse room = adminCreatesRoom("Expiry " + UUID.randomUUID(), 6);
        ApiClient apiClient = client("alice");

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Never confirmed")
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
                .roomId(room.getId()).title("Slot released")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        assertThat(rebooked.getStatus()).isEqualTo(BookingStatus.PENDING);
    }

    @Test
    void searchBookingsWithFilters() {
        RoomResponse room = adminCreatesRoom("Search " + UUID.randomUUID(), 8);
        ApiClient alice = client("alice");

        BookingResponse confirmedBooking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Confirmed one")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        bookings(alice).confirmBooking(confirmedBooking.getId());
        bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Pending one")
                .startsAt(tomorrowAt(11)).endsAt(tomorrowAt(12)));

        ApiClient bob = client("bob");
        bookings(bob).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Bob's booking")
                .startsAt(tomorrowAt(13)).endsAt(tomorrowAt(14)));

        // A USER always sees only their own bookings.
        BookingPage alicePage = bookings(alice).searchBookings(room.getId(), null, null, null, null, null, null);
        assertThat(alicePage.getItems()).hasSize(2);
        assertThat(alicePage.getItems()).extracting(BookingResponse::getOrganizerId)
                .containsOnly("alice");

        // The organizer filter matches the caller's own subject.
        BookingPage mine = bookings(alice).searchBookings(room.getId(), null, null, null, "alice", null, null);
        assertThat(mine.getItems()).extracting(BookingResponse::getOrganizerId).containsOnly("alice");

        // Asking for somebody else's bookings still yields only alice's own.
        BookingPage clamped = bookings(alice).searchBookings(room.getId(), null, null, null, "bob", null, null);
        assertThat(clamped.getItems()).extracting(BookingResponse::getOrganizerId).containsOnly("alice");

        // ADMIN can browse everyone's bookings for the room.
        ApiClient admin = client("admin");
        BookingPage adminPage = bookings(admin).searchBookings(room.getId(), null, null, null, null, null, null);
        assertThat(adminPage.getItems()).extracting(BookingResponse::getOrganizerId)
                .containsExactlyInAnyOrder("alice", "alice", "bob");

        // Filtering by a concrete organizer as ADMIN.
        BookingPage bobOnly = bookings(admin).searchBookings(room.getId(), null, null, null, "bob", null, null);
        assertThat(bobOnly.getItems()).extracting(BookingResponse::getOrganizerId).containsOnly("bob");

        BookingPage confirmedOnly =
                bookings(alice).searchBookings(room.getId(), BookingStatus.CONFIRMED, null, null, null, null, null);
        assertThat(confirmedOnly.getItems()).extracting(BookingResponse::getId)
                .containsExactly(confirmedBooking.getId());

        assertThat(bookings(alice)
                .searchBookings(room.getId(), BookingStatus.CANCELLED, null, null, null, null, null).getItems()).isEmpty();
    }

    @Test
    void nonUtcOffsetIsAcceptedAndStoredAsUtc() {
        RoomResponse room = adminCreatesRoom("Timezone " + UUID.randomUUID(), 4);
        ApiClient apiClient = client("alice");

        OffsetDateTime start = tomorrowAt(14).withOffsetSameInstant(ZoneOffset.of("+02:00"));
        OffsetDateTime end = tomorrowAt(15).withOffsetSameInstant(ZoneOffset.of("+02:00"));

        BookingResponse created = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Offset +02:00")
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
        RoomResponse room = adminCreatesRoom("Rate limit " + UUID.randomUUID(), 10);
        ApiClient apiClient = client("bob");

        // The rate limit (20/hour) is reset before every test by
        // resetRateLimitWindows(); here the budget is spent deliberately.
        for (int i = 0; i < 20; i++) {
            bookings(apiClient).createBooking(new CreateBookingRequest()
                    .roomId(room.getId()).title("Slot " + i)
                    .startsAt(tomorrowAt(9 + i / 2, (i % 2) * 30))
                    .endsAt(tomorrowAt(9 + i / 2, (i % 2) * 30 + 15)));
        }

        Failure limited = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("One too many")
                        .startsAt(tomorrowAt(22)).endsAt(tomorrowAt(23))));
        assertProblem(limited, 429, "RATE_LIMITED");
    }

    // ------------------------------------------------------------------
    // Statistics
    // ------------------------------------------------------------------

    @Test
    void statisticsJobAndAggregation() {
        ApiClient admin = client("admin");
        RoomResponse room = adminCreatesRoom("Stats job " + UUID.randomUUID(), 8);

        OffsetDateTime startsAt = Instant.now().plus(30, ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        OffsetDateTime endsAt = Instant.now().plus(150, ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        ApiClient alice = client("alice");
        BookingResponse booking = bookings(alice).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Statistics source")
                .startsAt(startsAt).endsAt(endsAt));
        bookings(alice).confirmBooking(booking.getId());

        // Manual job run is accepted for execution.
        JobRunResponse job = adminApi(admin).runStatisticsJob();
        assertThat(job.getAccepted()).isTrue();
        assertThat(job.getMessage()).isNotBlank();

        // The scheduled job window covers [today-30, today]; recalculate the
        // booking's days deterministically so the assertion is time-of-day safe.
        LocalDate fromDay = startsAt.toLocalDate();
        LocalDate toDay = endsAt.toLocalDate();
        statisticsService.recalculate(room.getId(), fromDay, toDay);

        ApiClient analyst = client("analyst");
        List<RoomStatisticsEntry> stats = statistics(analyst).getRoomStatistics(room.getId(), fromDay, toDay);
        assertThat(stats).isNotEmpty();
        assertThat(stats).allSatisfy(entry -> assertThat(entry.getRoomId()).isEqualTo(room.getId()));
        assertThat(stats.stream().mapToLong(RoomStatisticsEntry::getConfirmedCount).sum()).isEqualTo(1L);
        assertThat(stats.stream().mapToLong(RoomStatisticsEntry::getOccupiedSeconds).sum()).isEqualTo(7200L);

        Failure missing = expectFailure(analyst, () ->
                statistics(analyst).getRoomStatistics(UUID.randomUUID(), fromDay, toDay));
        assertProblem(missing, 404, "NOT_FOUND");
    }

    @Test
    void availableRoomsWithoutCapacityParamReturnsAllSizes() {
        // Regression: capacity is optional in the contract; a missing value
        // must not unbox to a NullPointerException (500).
        ApiClient apiClient = client("alice");
        RoomResponse tiny = adminCreatesRoom("No-cap tiny " + UUID.randomUUID(), 2);
        RoomResponse big = adminCreatesRoom("No-cap big " + UUID.randomUUID(), 25);

        List<RoomResponse> available = rooms(apiClient).findAvailableRooms(tomorrowAt(10), tomorrowAt(11), null);
        assertThat(available).extracting(RoomResponse::getId).contains(tiny.getId(), big.getId());
    }

    @Test
    void bookingForMissingRoomAndMissingBookingReturn404() {
        ApiClient apiClient = client("alice");

        Failure missingRoom = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(UUID.randomUUID()).title("Ghost room")
                        .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10))));
        assertProblem(missingRoom, 404, "NOT_FOUND");

        UUID ghost = UUID.randomUUID();
        Failure confirmMissing = expectFailure(apiClient, () -> bookings(apiClient).confirmBooking(ghost));
        assertProblem(confirmMissing, 404, "NOT_FOUND");

        Failure cancelMissing = expectFailure(apiClient, () -> bookings(apiClient).cancelBooking(ghost));
        assertProblem(cancelMissing, 404, "NOT_FOUND");

        Failure getMissing = expectFailure(apiClient, () -> bookings(apiClient).getBooking(ghost));
        assertProblem(getMissing, 404, "NOT_FOUND");
    }

    @Test
    void searchBookingsWithDateFilters() {
        RoomResponse room = adminCreatesRoom("Search dates " + UUID.randomUUID(), 8);
        ApiClient apiClient = client("alice");

        BookingResponse early = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Early")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));
        BookingResponse late = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Late")
                .startsAt(tomorrowAt(15)).endsAt(tomorrowAt(16)));

        // from/to filter on startsAt.
        BookingPage onlyLate = bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(14), tomorrowAt(17), null, null, null);
        assertThat(onlyLate.getItems()).extracting(BookingResponse::getId).containsExactly(late.getId());

        BookingPage onlyEarly = bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(8), tomorrowAt(11), null, null, null);
        assertThat(onlyEarly.getItems()).extracting(BookingResponse::getId).containsExactly(early.getId());

        // A window that contains neither booking.
        assertThat(bookings(apiClient).searchBookings(room.getId(), null,
                tomorrowAt(12), tomorrowAt(13), null, null, null).getItems()).isEmpty();
    }

    @Test
    void paginationBoundsAreEnforced() {
        RoomResponse room = adminCreatesRoom("Paging " + UUID.randomUUID(), 8);
        ApiClient apiClient = client("alice");

        // size=0 violates the contract (size minimum is 1) -> 400 from the
        // built-in method validation, mapped to the problem+json contract.
        Failure zeroSize = expectFailure(apiClient, () ->
                bookings(apiClient).searchBookings(room.getId(), null, null, null, null, null, 0));
        assertProblem(zeroSize, 400, "VALIDATION_FAILED");

        // size=150 passes the contract maximum (200) but the service clamps
        // the effective page size to 100.
        BookingPage clamped = bookings(apiClient).searchBookings(room.getId(), null, null, null, null, null, 150);
        assertThat(clamped.getSize()).isEqualTo(100);
    }

    @Test
    void statisticsInvertedRangeRejected() {
        ApiClient analyst = client("analyst");
        RoomResponse room = adminCreatesRoom("Stats range " + UUID.randomUUID(), 6);

        // from/to are required by the contract, so the generated client refuses
        // to send a call without them; the service-level default window
        // ([today-30, today]) is only reachable through internal service calls.
        // from after to -> 400.
        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        Failure inverted = expectFailure(analyst, () ->
                statistics(analyst).getRoomStatistics(room.getId(), day.plusDays(2), day));
        assertProblem(inverted, 400, "VALIDATION_FAILED");
    }

    @Test
    void confirmingCancelledBookingConflicts() {
        RoomResponse room = adminCreatesRoom("Cancelled confirm " + UUID.randomUUID(), 6);
        ApiClient apiClient = client("alice");

        BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Cancel then confirm")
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
        String aliceToken = token("alice");

        // Malformed JSON body -> 400 (HttpMessageNotReadableException).
        restTestClient.post().uri("/api/v1/bookings")
                .header("Authorization", "Bearer " + aliceToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{not valid json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.traceId").isNotEmpty();

        // Malformed UUID path variable -> 400 (MethodArgumentTypeMismatchException).
        restTestClient.get().uri("/api/v1/rooms/not-a-uuid")
                .header("Authorization", "Bearer " + aliceToken)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED");

        // Unknown path -> 404 (NoResourceFoundException).
        restTestClient.get().uri("/api/v1/definitely-not-a-path")
                .header("Authorization", "Bearer " + aliceToken)
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    void controllerAndServiceLayersLogEntryExitAndFailuresAroundCalls() {
        ch.qos.logback.classic.Logger aspectLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(LoggingAspect.class);
        aspectLogger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        aspectLogger.addAppender(appender);
        try {
            ApiClient apiClient = client("alice");
            RoomResponse room = adminCreatesRoom("Logged " + UUID.randomUUID(), 5);
            BookingResponse booking = bookings(apiClient).createBooking(new CreateBookingRequest()
                    .roomId(room.getId()).title("Logged meeting")
                    .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

            List<String> messages = appender.list.stream()
                    .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .toList();

            // Controller entry/exit is traced with the HTTP request context.
            assertThat(messages).anyMatch(m -> m.startsWith("Entering BookingController.createBooking [POST /api/v1/bookings]"));
            assertThat(messages).anyMatch(m -> m.startsWith("Exiting BookingController.createBooking [POST /api/v1/bookings]"));
            assertThat(messages).anyMatch(m -> m.startsWith("Entering RoomController.createRoom [POST /api/v1/rooms]"));

            // Service entry/exit is traced by the aspect (before/after executing).
            assertThat(messages).anyMatch(m -> m.startsWith("Entering BookingService.create"));
            assertThat(messages).anyMatch(m -> m.startsWith("Exiting BookingService.create"));
            assertThat(messages).anyMatch(m -> m.startsWith("Entering RoomService.create"));

            // A business-rule failure is logged at WARN without a stack trace.
            expectFailure(apiClient, () -> bookings(apiClient).createBooking(new CreateBookingRequest()
                    .roomId(room.getId()).title("Conflicting")
                    .startsAt(tomorrowAt(9, 30)).endsAt(tomorrowAt(11))));
            List<ch.qos.logback.classic.spi.ILoggingEvent> warnEvents = appender.list.stream()
                    .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN)
                    .toList();
            assertThat(warnEvents).anySatisfy(event -> {
                assertThat(event.getFormattedMessage()).contains("BookingController.createBooking [POST /api/v1/bookings] failed");
                assertThat(event.getThrowableProxy()).isNull();
            });
            assertThat(warnEvents).anySatisfy(event -> {
                assertThat(event.getFormattedMessage()).contains("BookingService.create failed");
                assertThat(event.getThrowableProxy()).isNull();
            });

            // Mutating calls are audited in audit_log: successful calls record
            // the action as *_CREATED, failed calls record as *_CREATE_FAILED.
            List<String> bookingActions = jdbcTemplate.queryForList(
                    "SELECT action FROM audit_log WHERE entity_id = ?", String.class, booking.getId().toString());
            assertThat(bookingActions).containsExactly("BOOKING_CREATED");
            String actor = jdbcTemplate.queryForObject(
                    "SELECT actor_id FROM audit_log WHERE entity_id = ? AND action = 'BOOKING_CREATED'",
                    String.class, booking.getId().toString());
            // The audit actor is the JWT subject.
            assertThat(actor).isEqualTo("alice");
            Integer roomAuditRows = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM audit_log WHERE entity_id = ?", Integer.class, room.getId().toString());
            assertThat(roomAuditRows).isEqualTo(1);
        } finally {
            aspectLogger.detachAppender(appender);
            aspectLogger.setLevel(null);
        }
    }

    /**
     * Rollback requirement: when a booking attempt fails, no partial business
     * change remains - exactly one booking row exists and the failed creation
     * wrote no audit entry.
     */
    @Test
    void failedOverlappingCreationLeavesNoPartialState() {
        ApiClient apiClient = client("alice");
        RoomResponse room = adminCreatesRoom("Rollback " + UUID.randomUUID(), 6);
        bookings(apiClient).createBooking(new CreateBookingRequest()
                .roomId(room.getId()).title("Original")
                .startsAt(tomorrowAt(9)).endsAt(tomorrowAt(10)));

        Failure conflict = expectFailure(apiClient, () ->
                bookings(apiClient).createBooking(new CreateBookingRequest()
                        .roomId(room.getId()).title("Conflicting")
                        .startsAt(tomorrowAt(9, 30)).endsAt(tomorrowAt(11))));
        assertProblem(conflict, 409, "BOOKING_CONFLICT");

        Integer bookingCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bookings WHERE room_id = ?", Integer.class, room.getId());
        assertThat(bookingCount).isEqualTo(1);

        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_log WHERE entity_id = ?", Integer.class, room.getId().toString());
        assertThat(auditRows).isEqualTo(1); // only ROOM_CREATED; failed booking has no room id
    }

    // ------------------------------------------------------------------
    // Not found
    // ------------------------------------------------------------------

    @Test
    void notFoundForMissingResources() {
        ApiClient apiClient = client("alice");

        Failure room = expectFailure(apiClient, () -> rooms(apiClient).getRoom(UUID.randomUUID()));
        assertProblem(room, 404, "NOT_FOUND");

        Failure booking = expectFailure(apiClient, () ->
                bookings(apiClient).getBooking(UUID.randomUUID()));
        assertProblem(booking, 404, "NOT_FOUND");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** OAuth2 password grant against the booking-api client in the realm. */
    private static String fetchToken(KeycloakContainer keycloak, String username, String password) {
        String tokenUri = keycloak.getAuthServerUrl() + "/realms/booking/protocol/openid-connect/token";
        org.springframework.util.LinkedMultiValueMap<String, String> form =
                new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", "booking-api");
        form.add("client_secret", "booking-api-secret");
        form.add("username", username);
        form.add("password", password);
        @SuppressWarnings("unchecked")
        Map<String, Object> response = new org.springframework.web.client.RestTemplate()
                .postForObject(tokenUri, form, Map.class);
        Object accessToken = response != null ? response.get("access_token") : null;
        if (!(accessToken instanceof String token) || token.isBlank()) {
            throw new IllegalStateException("No access token returned for user " + username);
        }
        return token;
    }

    /** Bearer token for one of the realm's test users (cached). */
    static String token(String username) {
        return TOKEN_CACHE.computeIfAbsent(username, user -> switch (user) {
            case "alice" -> fetchToken(KEYCLOAK, "alice", "alice-password");
            case "bob" -> fetchToken(KEYCLOAK, "bob", "bob-password");
            case "admin" -> fetchToken(KEYCLOAK, "admin", "admin-password");
            case "analyst" -> fetchToken(KEYCLOAK, "analyst", "analyst-password");
            case "operator" -> fetchToken(KEYCLOAK, "operator", "operator-password");
            default -> throw new IllegalArgumentException("Unknown test user " + user);
        });
    }

    /**
     * A syntactically plausible JWT with a foreign issuer and a fake
     * signature - the resource server must reject it (401).
     */
    private static String forgedTokenWithForeignIssuer() {
        String header = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"RS256\"}".getBytes());
        String payloadJson = "{\"sub\":\"ghost\",\"iss\":\"https://evil.example.org/realms/booking\","
                + "\"exp\":" + (Instant.now().plusSeconds(600)).getEpochSecond() + "}";
        String payload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes());
        return header + "." + payload + ".fakesignature";
    }

    /** An authenticated client acting as the given realm user. */
    private ApiClient client(String username) {
        ApiClient apiClient = clientWithoutToken();
        apiClient.setBearerToken(token(username));
        return apiClient;
    }

    /** Client without credentials - exercises the 401 paths. */
    private ApiClient clientWithoutToken() {
        ApiClient apiClient = new ApiClient();
        apiClient.setBasePath("http://localhost:" + port);
        return apiClient;
    }

    /** ADMIN helper: the rooms API requires the ADMIN role for mutations. */
    private RoomResponse adminCreatesRoom(String name, int capacity) {
        return rooms(client("admin")).createRoom(
                new CreateRoomRequest().name(name).capacity(capacity).location("Floor 1"));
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
