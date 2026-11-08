package com.booking.service;

import com.booking.domain.Room;
import com.booking.domain.RoomStatus;
import com.booking.repository.RoomRepository;
import com.booking.web.error.ApiExceptions;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Business logic for rooms: create, view, edit, deactivate, availability.
 * <p>
 * Rules:
 * <ul>
 *   <li>name is required, capacity must be greater than zero;</li>
 *   <li>deactivation never deletes history - the room is only flagged DISABLED;</li>
 *   <li>a DISABLED room cannot be booked (enforced here and in availability search).</li>
 * </ul>
 */
@Service
public class RoomService {

    private final RoomRepository roomRepository;
    private final Clock clock;

    public RoomService(RoomRepository roomRepository, Clock clock) {
        this.roomRepository = roomRepository;
        this.clock = clock;
    }

    @Transactional
    public Room create(String name, int capacity, String location) {
        validateName(name);
        validateCapacity(capacity);
        Room room = new Room(name.trim(), capacity, location);
        room.setTimestamps(clock.instant());
        return roomRepository.save(room);
    }

    @Transactional(readOnly = true)
    public Room get(UUID roomId) {
        return roomRepository.findById(roomId)
                .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId)));
    }

    @Transactional(readOnly = true)
    public Page<Room> list(String name, RoomStatus status, String location, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size), Sort.by("name"));
        return roomRepository.findAll(
                RoomRepository.matchingFilters(trimToNull(name), status, trimToNull(location)), pageable);
    }

    /**
     * Partial update. When {@code expectedVersion} is provided it must match the
     * current room version, otherwise a 409 conflict is raised (optimistic locking).
     */
    @Transactional
    public Room update(UUID roomId, String name, Integer capacity, String location, Long expectedVersion) {
        Room room = get(roomId);
        if (expectedVersion != null && expectedVersion != room.getVersion()) {
            throw ApiExceptions.concurrentModification(
                    "Room %s was modified concurrently (expected version %d, current %d)"
                            .formatted(roomId, expectedVersion, room.getVersion()));
        }
        if (name != null) {
            validateName(name);
        }
        if (capacity != null) {
            validateCapacity(capacity);
        }
        room.update(name, capacity, location);
        room.touch(clock.instant());
        return roomRepository.save(room);
    }

    /**
     * Deactivates the room. Idempotent: disabling an already DISABLED room is a
     * no-op. History (bookings, statistics, audit) is preserved.
     */
    @Transactional
    public Room disable(UUID roomId) {
        Room room = get(roomId);
        room.disable();
        room.touch(clock.instant());
        return roomRepository.save(room);
    }

    /**
     * ACTIVE rooms with capacity >= the requested capacity, free for the whole
     * half-open interval [startsAt, endsAt).
     */
    @Transactional(readOnly = true)
    public List<Room> findAvailable(Instant startsAt, Instant endsAt, int capacity) {
        validateInterval(startsAt, endsAt);
        validateCapacity(capacity);
        return roomRepository.findAvailable(startsAt, endsAt, capacity);
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank()) {
            throw ApiExceptions.validation("Room name is required");
        }
    }

    private static void validateCapacity(int capacity) {
        if (capacity <= 0) {
            throw ApiExceptions.validation("Room capacity must be greater than zero");
        }
    }

    private void validateInterval(Instant startsAt, Instant endsAt) {
        if (startsAt == null || endsAt == null) {
            throw ApiExceptions.validation("startsAt and endsAt are required");
        }
        if (!startsAt.isBefore(endsAt)) {
            throw ApiExceptions.validation("startsAt must be before endsAt");
        }
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, 100);
    }
}
