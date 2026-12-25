package com.booking.service;

import com.booking.domain.AuditLog;
import com.booking.repository.AuditLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AuditService}: metadata serialization, null handling
 * and the guarantee that audit failures never break the main business flow
 * (audit writes are REQUIRES_NEW and exceptions are swallowed).
 */
@ExtendWith(MockitoExtension.class)
class AuditServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");

    @Mock
    private AuditLogRepository auditLogRepository;

    private AuditService service;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = JsonMapper.builder().build();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new AuditService(auditLogRepository, objectMapper, clock);
    }

    @Test
    void recordSerializesMetadataAndUsesEntityId() {
        UUID entityId = UUID.randomUUID();

        service.record("user-1", "BOOKING_CREATED", "BOOKING", entityId, Map.of("roomId", "abc"));

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        AuditLog saved = captor.getValue();
        assertThat(saved.getActorId()).isEqualTo("user-1");
        assertThat(saved.getAction()).isEqualTo("BOOKING_CREATED");
        assertThat(saved.getEntityType()).isEqualTo("BOOKING");
        assertThat(saved.getEntityId()).isEqualTo(entityId.toString());
        assertThat(saved.getMetadata()).isEqualTo("{\"roomId\":\"abc\"}");
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getId()).isNull();
    }

    @Test
    void recordHandlesNullMetadataAndNullEntityId() {
        service.record("system", "STATISTICS_JOB_RUN", "JOB", null, null);

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        AuditLog saved = captor.getValue();
        assertThat(saved.getEntityId()).isEqualTo("n/a");
        assertThat(saved.getMetadata()).isNull();
    }

    @Test
    void recordSwallowsRepositoryFailuresSoAuditNeverBreaksMainFlow() {
        when(auditLogRepository.save(any()))
                .thenThrow(new DataAccessResourceFailureException("audit db down"));

        assertThatCode(() -> service.record("user-1", "ROOM_CREATED", "ROOM",
                        UUID.randomUUID(), Map.of("capacity", 10)))
                .doesNotThrowAnyException();
    }

    @Test
    void recordSwallowsSerializationFailures() {
        // A metadata value that Jackson cannot serialize: a self-referencing map
        // makes the ObjectMapper throw on the cyclic reference. (Note: Jackson 3
        // serializes plain empty beans to {} by default, so an empty Object would
        // NOT fail here.)
        Map<String, Object> selfReferencing = new HashMap<>();
        selfReferencing.put("self", selfReferencing);

        assertThatCode(() -> service.record("user-1", "ROOM_CREATED", "ROOM",
                        UUID.randomUUID(), selfReferencing))
                .doesNotThrowAnyException();
        verify(auditLogRepository, never()).save(any());
    }

    @Test
    void auditEventRequiresAction() {
        for (String action : new String[] {null, "  "}) {
            assertThatThrownBy(() -> new AuditEvent("user-1", action, "ROOM", null, NOW, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("action");
        }
    }

    @Test
    void auditEventSnapshotsMetadata() {
        Map<String, Object> metadata = new HashMap<>(Map.of("capacity", 10));
        AuditEvent event = new AuditEvent("user-1", "ROOM_CREATED", "ROOM", null, NOW, metadata);

        metadata.put("capacity", 99);

        assertThat(event.metadata()).containsExactly(Map.entry("capacity", 10));
    }
}
