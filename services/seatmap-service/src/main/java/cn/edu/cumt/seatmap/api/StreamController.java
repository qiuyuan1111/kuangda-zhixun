package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.api.DetailController.Response;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Objects;
import java.util.UUID;

@RestController
public final class StreamController {
    private static final Logger LOG = LoggerFactory.getLogger(StreamController.class);
    private static final String PAGE_HEADER = "X-Page-Id";
    private static final String STREAM_ROUTE = "/api/v1/seatmap/rooms/{roomId}/stream";

    private final DetailController.IdentityResolver identities;
    private final SeatStreamService service;
    private final SseStreamTransport transport;

    public StreamController(DetailController.IdentityResolver identities, SeatStreamService service,
                            SseStreamTransport transport) {
        this.identities = Objects.requireNonNull(identities);
        this.service = Objects.requireNonNull(service);
        this.transport = Objects.requireNonNull(transport);
    }

    @GetMapping(STREAM_ROUTE)
    public ResponseEntity<SseEmitter> stream(@PathVariable String roomId, HttpServletRequest request,
                                             Principal principal) {
        UUID traceId;
        try {
            traceId = DetailErrorAdvice.trace(request);
        } catch (IllegalArgumentException malformed) {
            throw new StreamFailure(40001, UUID.randomUUID());
        }
        String pageId;
        try {
            pageId = singleHeader(request, PAGE_HEADER);
            if (roomId.isBlank() || roomId.codePointCount(0, roomId.length()) > 64) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new StreamFailure(40001, traceId);
        }
        Caller caller;
        try {
            caller = principal == null ? null : identities.resolve(principal, roomId);
        } catch (RuntimeException failure) {
            logFailure(traceId, 50001, failure);
            throw new StreamFailure(50001, traceId);
        }
        SeatStreamService.OpenResult result;
        try {
            result = service.open(caller, roomId, pageId, traceId);
        } catch (DataAccessException | TransactionException unavailable) {
            logFailure(traceId, 50301, unavailable);
            throw new StreamFailure(50301, traceId);
        } catch (RuntimeException failure) {
            logFailure(traceId, 50001, failure);
            throw new StreamFailure(50001, traceId);
        }
        if (result instanceof SeatStreamService.Denied denied) {
            throw new StreamFailure(denied.denial().code, traceId);
        }
        SeatStreamService.Opened opened = (SeatStreamService.Opened) result;
        SseEmitter emitter;
        try {
            emitter = transport.connect(opened.session());
        } catch (RuntimeException failure) {
            logFailure(traceId, 50001, failure);
            throw new StreamFailure(50001, traceId);
        }
        return ResponseEntity.ok().header(DetailErrorAdvice.TRACE, traceId.toString())
                .contentType(new MediaType(MediaType.TEXT_EVENT_STREAM, StandardCharsets.UTF_8)).body(emitter);
    }

    @ExceptionHandler(StreamFailure.class)
    ResponseEntity<Response> failure(StreamFailure failure) {
        return DetailErrorAdvice.error(failure.code, failure.traceId);
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            throw new IllegalArgumentException();
        }
        String value = values.nextElement();
        if (values.hasMoreElements() || value.isBlank()) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static void logFailure(UUID traceId, int code, RuntimeException failure) {
        LOG.atError().addKeyValue("service", "seatmap-service")
                .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                .addKeyValue("traceId", traceId).addKeyValue("event", "STREAM_FAILED")
                .addKeyValue("route", STREAM_ROUTE).addKeyValue("code", code)
                .addKeyValue("status", code / 100).addKeyValue("outcome", "FAILURE")
                .addKeyValue("exception", failure.getClass().getSimpleName()).log("座位状态订阅请求失败");
    }

    private static final class StreamFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int code;
        private final UUID traceId;

        private StreamFailure(int code, UUID traceId) {
            super(null, null, false, false);
            this.code = code;
            this.traceId = traceId;
        }
    }
}
