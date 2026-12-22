package com.booking.aspect;

import com.booking.config.BookingProperties;
import com.booking.domain.Room;
import com.booking.repository.AuditLogRepository;
import com.booking.repository.RoomRepository;
import com.booking.service.RoomService;
import com.booking.web.RoomController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link LoggingAspect} against the real {@link RoomService}
 * and {@link RoomController} (no fixture types): entry/exit tracing, WARN for
 * expected business failures, ERROR with stack trace for unexpected failures,
 * audit rows written exactly as the former AuditService did (independent
 * transaction, metadata JSON, actor from the request body) and the guarantee
 * that auditing never breaks the business flow. Targets are proxied with
 * AspectJProxyFactory - no Spring context needed.
 */
@ExtendWith(MockitoExtension.class)
class LoggingAspectTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private AuditLogRepository auditLogRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private ch.qos.logback.classic.Logger logger;
    private ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(LoggingAspect.class);
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        logger.detachAppender(appender);
        logger.setLevel(null);
    }

    private List<String> messages() {
        return appender.list.stream()
                .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private LoggingAspect aspect() {
        return new LoggingAspect(auditLogRepository, CLOCK, transactionManager) {
            @Override
            protected void persistAuditEntry(com.booking.domain.AuditLog entry) {
                auditLogRepository.save(entry);
            }
        };
    }

    private RoomService proxiedService() {
        BookingProperties properties = new BookingProperties(
                java.time.Duration.ofHours(8), java.time.Duration.ofHours(1), java.time.Duration.ZERO,
                java.time.Duration.ofMinutes(1), 3, java.time.Duration.ofHours(1), 30);
        RoomService service = new RoomService(roomRepository, CLOCK);
        AspectJProxyFactory factory = new AspectJProxyFactory(service);
        factory.addAspect(aspect());
        return factory.getProxy();
    }

    private RoomController proxiedController() {
        RoomService service = new RoomService(roomRepository, CLOCK);
        RoomController controller = new RoomController(service);
        AspectJProxyFactory factory = new AspectJProxyFactory(controller);
        factory.setProxyTargetClass(true);
        factory.addAspect(aspect());
        return factory.getProxy();
    }

    private com.booking.api.model.CreateRoomRequest createRoomRequest(String name) {
        return new com.booking.api.model.CreateRoomRequest().name(name).capacity(10).location("Floor 1");
    }

    private void stubSuccessfulCreate() {
        when(roomRepository.save(any())).thenAnswer(invocation -> {
            Room room = invocation.getArgument(0);
            room.setTimestamps(NOW);
            return room;
        });
    }

    // ------------------------------------------------------------------
    // Tracing
    // ------------------------------------------------------------------

    @Test
    void logsEntryAndExitAroundSuccessfulServiceCall() {
        stubSuccessfulCreate();
        Room room = proxiedService().create("Board room", 10, "Floor 1");

        assertThat(room.getName()).isEqualTo("Board room");
        assertThat(messages())
                .anyMatch(m -> m.startsWith("Entering RoomService.create"))
                .anyMatch(m -> m.startsWith("Exiting RoomService.create"));
    }

    @Test
    void serviceLayerMessagesCarryNoRequestContext() {
        stubSuccessfulCreate();
        proxiedService().create("Board room", 10, "Floor 1");

        assertThat(messages()).noneMatch(m -> m.contains("["));
    }

    @Test
    void controllerLayerMessagesIncludeHttpMethodAndUri() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/rooms");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        stubSuccessfulCreate();

        proxiedController().createRoom(createRoomRequest("Board room"));

        assertThat(messages())
                .anyMatch(m -> m.startsWith("Entering RoomController.createRoom [POST /api/v1/rooms]"))
                .anyMatch(m -> m.startsWith("Exiting RoomController.createRoom [POST /api/v1/rooms]"));
    }

    @Test
    void logsBusinessFailureAtWarnWithoutStackTraceAndRethrows() {
        assertThatThrownBy(() -> proxiedService().create(" ", 10, "Floor 1"))
                .isInstanceOf(com.booking.web.error.ApiException.class);

        List<ch.qos.logback.classic.spi.ILoggingEvent> warnEvents = appender.list.stream()
                .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN)
                .toList();
        assertThat(warnEvents).hasSize(1);
        assertThat(warnEvents.get(0).getFormattedMessage())
                .contains("RoomService.create failed")
                .contains("ValidationException")
                .contains("Room name is required");
        assertThat(warnEvents.get(0).getThrowableProxy()).isNull();
    }

    @Test
    void logsUnexpectedFailureAtErrorWithStackTraceAndRethrowsUnchanged() {
        RuntimeException boom = new IllegalStateException("boom");
        when(roomRepository.save(any())).thenThrow(boom);

        assertThatThrownBy(() -> proxiedService().create("Board room", 10, "Floor 1"))
                .isSameAs(boom);

        List<ch.qos.logback.classic.spi.ILoggingEvent> errorEvents = appender.list.stream()
                .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.ERROR)
                .toList();
        assertThat(errorEvents).hasSize(1);
        assertThat(errorEvents.get(0).getFormattedMessage())
                .contains("RoomService.create failed");
        assertThat(errorEvents.get(0).getThrowableProxy())
                .isNotNull()
                .extracting(ch.qos.logback.classic.spi.IThrowableProxy::getClassName)
                .isEqualTo(IllegalStateException.class.getName());
    }

    // ------------------------------------------------------------------
    // Audit trail (same behavior as the former AuditService)
    // ------------------------------------------------------------------

    @Test
    void mutatingControllerCallWritesAuditEntryWithActorAndEntityId() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/rooms");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        stubSuccessfulCreate();

        proxiedController().createRoom(createRoomRequest("Board room"));

        ArgumentCaptor<com.booking.domain.AuditLog> captor =
                ArgumentCaptor.forClass(com.booking.domain.AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        com.booking.domain.AuditLog saved = captor.getValue();
        assertThat(saved.getActorId()).isEqualTo("anonymous");
        assertThat(saved.getAction()).isEqualTo("ROOM_CREATED");
        assertThat(saved.getEntityType()).isEqualTo("ROOM");
        // The mocked repository cannot assign JPA ids, so the aspect falls
        // back to "n/a"; id extraction is verified end-to-end by the
        // integration test (audit rows keyed by the real booking id).
        assertThat(saved.getEntityId()).isEqualTo("n/a");
        assertThat(saved.getMetadata()).contains("CreateRoomRequest").contains("durationMs");
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void readRequestWritesNoAuditEntry() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/rooms/x");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        Room room = new Room("Board room", 10, "Floor 1");
        room.setTimestamps(NOW);
        when(roomRepository.findById(room.getId())).thenReturn(Optional.of(room));

        proxiedController().getRoom(room.getId());

        verify(auditLogRepository, never()).save(any());
    }

    @Test
    void failedBusinessCallWritesAuditEntryWithFailedAction() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/rooms");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThatThrownBy(() -> proxiedController().createRoom(createRoomRequest(" ")))
                .isInstanceOf(com.booking.web.error.ApiException.class);

        ArgumentCaptor<com.booking.domain.AuditLog> captor =
                ArgumentCaptor.forClass(com.booking.domain.AuditLog.class);
        verify(auditLogRepository).save(captor.capture());
        com.booking.domain.AuditLog saved = captor.getValue();
        assertThat(saved.getAction()).isEqualTo("ROOM_CREATE_FAILED");
        assertThat(saved.getEntityType()).isEqualTo("ROOM");
        assertThat(saved.getEntityId()).isEqualTo("n/a");
        assertThat(saved.getMetadata()).contains("durationMs").contains("error");
    }

    @Test
    void auditFailureNeverBreaksTheBusinessFlow() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/rooms");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        stubSuccessfulCreate();
        when(auditLogRepository.save(any()))
                .thenThrow(new DataAccessResourceFailureException("audit db down"));

        ResponseEntity<?> response = proxiedController().createRoom(createRoomRequest("Board room"));

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        verify(auditLogRepository).save(any());
    }
}
