package com.booking.web;

import com.booking.api.RoomsApi;
import com.booking.api.model.*;
import com.booking.domain.Room;
import com.booking.service.RoomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * REST adapter for the generated {@link RoomsApi} contract.
 * <p>
 * Role rules (spec sections 4 and 8): creating, editing and deactivating
 * rooms is ADMIN-only; viewing rooms and searching availability is open to
 * any authenticated caller. The service layer enforces the business rules
 * (name required, capacity > 0, DISABLED rooms cannot be booked).
 */
@RestController
public class RoomController implements RoomsApi {

    private final RoomService roomService;

    public RoomController(RoomService roomService) {
        this.roomService = roomService;
    }

    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<RoomResponse> createRoom(CreateRoomRequest createRoomRequest) {
        Room room = roomService.create(
                createRoomRequest.getName(),
                createRoomRequest.getCapacity(),
                createRoomRequest.getLocation());
        return ResponseEntity.status(HttpStatus.CREATED).body(DtoMappers.toDto(room));
    }

    @Override
    public ResponseEntity<RoomResponse> getRoom(UUID roomId) {
        return ResponseEntity.ok(DtoMappers.toDto(roomService.get(roomId)));
    }

    @Operation(security = @SecurityRequirement(name = "bearerAuth"))
    @GetMapping("/debug/authorities")
    public ResponseEntity<?> debugAuthorities() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        return ResponseEntity.ok(Map.of(
                "username", authentication.getName(),
                "authorities", authentication.getAuthorities(),
                "authenticated", authentication.isAuthenticated()
        ));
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
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<RoomResponse> updateRoom(UUID roomId, UpdateRoomRequest updateRoomRequest) {
        Room room = roomService.update(
                roomId,
                updateRoomRequest.getName(),
                updateRoomRequest.getCapacity(),
                updateRoomRequest.getLocation(),
                updateRoomRequest.getVersion());
        return ResponseEntity.ok(DtoMappers.toDto(room));
    }

    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<RoomResponse> disableRoom(UUID roomId) {
        Room room = roomService.disable(roomId);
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

