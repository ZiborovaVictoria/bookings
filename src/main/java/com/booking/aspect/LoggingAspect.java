package com.booking.aspect;

import com.booking.domain.AuditLog;
import com.booking.repository.AuditLogRepository;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Aspect
@Component
public class LoggingAspect {

    private static final Logger log = LoggerFactory.getLogger(LoggingAspect.class);

    private static final String ANONYMOUS = "anonymous";
    private static final String NO_ENTITY = "n/a";

    private final AuditLogRepository auditLogRepository;
    private final Clock clock;
    private final TransactionTemplate auditTransaction;

    public LoggingAspect(AuditLogRepository auditLogRepository,
                         Clock clock,
                         PlatformTransactionManager transactionManager) {
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
        this.auditTransaction = new TransactionTemplate(transactionManager);
        this.auditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Pointcut("execution(public * com.booking.service..*Service.*(..))")
    void serviceLayer() {
    }

    @Pointcut("execution(public * com.booking.web..*Controller.*(..))")
    void controllerLayer() {
    }

    @Around("controllerLayer()")
    public Object traceAndLogController(ProceedingJoinPoint joinPoint) throws Throwable {
        return traceAndLog(joinPoint, requestContext(), true);
    }

    @Around("serviceLayer()")
    public Object traceAndLogService(ProceedingJoinPoint joinPoint) throws Throwable {
        return traceAndLog(joinPoint, null, false);
    }

    private Object traceAndLog(ProceedingJoinPoint joinPoint, String requestContext, boolean isController) throws Throwable {
        String signature = describe(joinPoint);
        Instant entryTime = clock.instant();
        Object result = null;
        Throwable exception = null;

        try {
            log.debug("Entering {}{}", signature, requestContext != null ? requestContext : "");
            long startNanos = System.nanoTime();
            result = joinPoint.proceed();
            long durationNanos = System.nanoTime() - startNanos;

            log.debug("Exiting {}{} after {}ms", signature, requestContext != null ? requestContext : "", 
                    Duration.ofNanos(durationNanos).toMillis());
        } catch (RuntimeException e) {
            exception = e;
            Instant exitTime = clock.instant();
            if (isExpectedFailure(e)) {
                log.warn("{}{} failed after {}ms: {}: {}", signature, 
                        requestContext != null ? requestContext : "", 
                        Duration.between(entryTime, exitTime).toMillis(),
                        e.getClass().getSimpleName(), e.getMessage());
            } else {
                log.error("{}{} failed after {}ms with {}: {}", signature, 
                        requestContext != null ? requestContext : "", 
                        Duration.between(entryTime, exitTime).toMillis(),
                        e.getClass().getSimpleName(), e.getMessage(), e);
            }

            if (shouldAuditRequest(isController)) {
                auditFailure(joinPoint, e, Duration.between(entryTime, exitTime).toMillis());
            }

            throw e;
        }

        Instant exitTime = clock.instant();
        long durationMs = Duration.between(entryTime, exitTime).toMillis();

        if (shouldAuditRequest(isController)) {
            auditSuccess(joinPoint, result, durationMs);
        }

        return result;
    }

    private void auditSuccess(ProceedingJoinPoint joinPoint, Object result, long durationMs) {
        try {
            String action = determineAction(joinPoint.getSignature().getName(), null);
            String entityType = determineEntityType(joinPoint);
            String actorId = determineActorId(joinPoint.getArgs());
            String entityId = determineEntityId(result, null, joinPoint.getArgs());
            String metadata = buildMetadataJson(joinPoint.getArgs(), durationMs, null);

            persistAuditEntry(new AuditLog(
                    actorId,
                    action,
                    entityType,
                    entityId,
                    metadata,
                    clock.instant()
            ));
        } catch (Exception auditEx) {
            log.warn("Failed to write audit entry for {}", describe(joinPoint), auditEx);
        }
    }

    private void auditFailure(ProceedingJoinPoint joinPoint, RuntimeException exception, long durationMs) {
        try {
            String action = determineAction(joinPoint.getSignature().getName(), exception);
            String entityType = determineEntityType(joinPoint);
            String actorId = determineActorId(joinPoint.getArgs());
            String entityId = determineEntityId(null, exception, joinPoint.getArgs());
            String metadata = buildMetadataJson(joinPoint.getArgs(), durationMs, exception);

            persistAuditEntry(new AuditLog(
                    actorId,
                    action,
                    entityType,
                    entityId,
                    metadata,
                    clock.instant()
            ));
        } catch (Exception auditEx) {
            log.warn("Failed to write audit entry for {}", describe(joinPoint), auditEx);
        }
    }

    private boolean isExpectedFailure(RuntimeException e) {
        return e instanceof com.booking.web.error.ApiException;
    }

    private boolean shouldAuditRequest(boolean isController) {
        if (!isController) return false;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            String method = attributes.getRequest().getMethod();
            return !"GET".equalsIgnoreCase(method)
                    && !"HEAD".equalsIgnoreCase(method)
                    && !"OPTIONS".equalsIgnoreCase(method);
        }
        return false;
    }

    private String determineAction(String methodName, Throwable exception) {
        int split = findMethodSplit(methodName);
        String verb = split < 0 ? methodName : methodName.substring(0, split);
        String object = split < 0 ? "" : methodName.substring(split);

        String verbPart;
        if (exception != null) {
            verbPart = verb.toUpperCase(Locale.ROOT);
        } else {
            verbPart = pastTense(verb.toUpperCase(Locale.ROOT));
        }

        String baseAction = object.isEmpty() ? verbPart : object.toUpperCase(Locale.ROOT) + "_" + verbPart;
        return exception != null ? baseAction + "_FAILED" : baseAction;
    }

    private int findMethodSplit(String methodName) {
        for (int i = 1; i < methodName.length(); i++) {
            if (Character.isUpperCase(methodName.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private String pastTense(String verb) {
        return switch (verb) {
            case "CREATE" -> "CREATED";
            case "UPDATE" -> "UPDATED";
            case "DELETE" -> "DELETED";
            case "CONFIRM" -> "CONFIRMED";
            case "CANCEL" -> "CANCELLED";
            case "DISABLE" -> "DISABLED";
            default -> verb;
        };
    }

    private String determineEntityType(ProceedingJoinPoint joinPoint) {
        String simple = joinPoint.getSignature().getDeclaringType().getSimpleName();
        return simple.replaceFirst("Controller$", "").toUpperCase(Locale.ROOT);
    }

    private String determineActorId(Object[] args) {
        for (Object arg : args) {
            if (arg == null) continue;
            try {
                Method getter = arg.getClass().getMethod("getOrganizerId");
                Object value = getter.invoke(arg);
                if (value instanceof String s && !s.isBlank()) {
                    return s;
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return securitySubjectId();
    }

    /**
     * The authenticated JWT subject is the audit actor for booking endpoints
     * (spec section 11: actorId in logs/audit when allowed). Returns
     * "anonymous" when authentication is disabled (permit-all chain).
     */
    private static String securitySubjectId() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext()
                .getAuthentication()
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken token) {
            String subject = token.getName();
            if (subject != null && !subject.isBlank()) {
                return subject;
            }
        }
        return ANONYMOUS;
    }

    private String determineEntityId(Object result, Throwable exception, Object[] args) {
        if (exception != null) {
            for (Object arg : args) {
                if (arg instanceof UUID id) return id.toString();
                if (arg != null) {
                    try {
                        Method getter = arg.getClass().getMethod("getId");
                        Object value = getter.invoke(arg);
                        if (value instanceof UUID id) return id.toString();
                    } catch (ReflectiveOperationException ignored) {
                    }
                }
            }
            return NO_ENTITY;
        }

        Object body = result;
        if (body instanceof ResponseEntity<?> response) {
            body = response.getBody();
        }
        if (body != null) {
            try {
                Method getter = body.getClass().getMethod("getId");
                Object value = getter.invoke(body);
                if (value instanceof UUID id) return id.toString();
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return NO_ENTITY;
    }

    private String buildMetadataJson(Object[] args, long durationMs, Throwable exception) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("args", Arrays.stream(args)
                .map(arg -> arg == null ? null : arg.getClass().getSimpleName())
                .toList());
        metadata.put("durationMs", durationMs);
        if (exception != null) {
            metadata.put("error", exception.getClass().getSimpleName());
            metadata.put("message", exception.getMessage());
        }
        try {
            return new com.fasterxml.jackson.databind.json.JsonMapper().writeValueAsString(metadata);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize audit metadata", e);
        }
    }

    protected void persistAuditEntry(AuditLog entry) {
        auditTransaction.executeWithoutResult(status -> auditLogRepository.save(entry));
    }

    private static String describe(ProceedingJoinPoint joinPoint) {
        Class<?> declaringType = joinPoint.getSignature().getDeclaringType();
        return declaringType.getSimpleName() + "." + joinPoint.getSignature().getName();
    }

    private static String requestContext() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            var request = attributes.getRequest();
            return " [%s %s]".formatted(request.getMethod(), request.getRequestURI());
        }
        return "";
    }
}