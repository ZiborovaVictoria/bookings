package com.booking.web;

import com.booking.api.RoomsApi;
import com.booking.api.model.CreateRoomRequest;
import com.booking.api.model.RoomPage;
import com.booking.api.model.RoomResponse;
import com.booking.api.model.RoomStatus;
import com.booking.api.model.UpdateRoomRequest;
import com.booking.domain.Room;
import com.booking.service.AuditService;
import com.booking.service.RoomService;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * REST adapter for the generated {@link RoomsApi} contract.
 * <p>
 * Authentication is currently disabled: all endpoints are open to any caller.
 * The service layer enforces the business rules (name required, capacity > 0,
 * DISABLED rooms cannot be booked).
 */
@RestController
public class RoomController implements RoomsApi {

    private final RoomService roomService;
    private final AuditService auditService;

    public RoomController(RoomService roomService, AuditService auditService) {
        this.roomService = roomService;
        this.auditService = auditService;
    }

    @Override
    public ResponseEntity<RoomResponse> createRoom(CreateRoomRequest createRoomRequest) {
        Room room = roomService.create(
                createRoomRequest.getName(),
                createRoomRequest.getCapacity(),
                createRoomRequest.getLocation());
        auditService.record("anonymous", "ROOM_CREATED", "ROOM", room.getId(),
                Map.of("name", room.getName(), "capacity", room.getCapacity()));
        return ResponseEntity.status(HttpStatus.CREATED).body(DtoMappers.toDto(room));
    }

    @Override
    public ResponseEntity<RoomResponse> getRoom(UUID roomId) {
        return ResponseEntity.ok(DtoMappers.toDto(roomService.get(roomId)));
    }

    @Override
    public ResponseEntity<RoomPage> listRooms(String name, RoomStatus status, String location,
                                              Integer page, Integer size) {
        Page<Room> result = roomService.list(
                name,
                status == null ? null : com.booking.domain.RoomStatus.valueOf(status.name()),
                location,
                page == null ? 0 : page,
                size == null ? 20 : size);
        return ResponseEntity.ok(DtoMappers.toRoomPage(result));
    }

    @Override
    public ResponseEntity<RoomResponse> updateRoom(UUID roomId, UpdateRoomRequest updateRoomRequest) {
        Room room = roomService.update(
                roomId,
                updateRoomRequest.getName(),
                updateRoomRequest.getCapacity(),
                updateRoomRequest.getLocation(),
                updateRoomRequest.getVersion());
        auditService.record("anonymous", "ROOM_UPDATED", "ROOM", room.getId(),
                Map.of("name", room.getName(), "capacity", room.getCapacity()));
        return ResponseEntity.ok(DtoMappers.toDto(room));
    }

    @Override
    public ResponseEntity<RoomResponse> disableRoom(UUID roomId) {
        Room room = roomService.disable(roomId);
        auditService.record("anonymous", "ROOM_DISABLED", "ROOM", room.getId(), Map.of());
        return ResponseEntity.ok(DtoMappers.toDto(room));
    }

    @Override
    public ResponseEntity<List<RoomResponse>> findAvailableRooms(java.time.OffsetDateTime startsAt,
                                                                 java.time.OffsetDateTime endsAt,
                                                                 Integer capacity) {
        // The contract declares capacity as optional; a missing value means
        // "no minimum capacity" (0). Passing the Integer straight into the
        // int parameter would auto-unbox null to a NullPointerException (500).
        List<RoomResponse> rooms = roomService.findAvailable(
                        DtoMappers.toInstant(startsAt),
                        DtoMappers.toInstant(endsAt),
                        capacity == null ? 0 : capacity)
                .stream()
                .map(DtoMappers::toDto)
                .toList();
        return ResponseEntity.ok(rooms);
    }
}
