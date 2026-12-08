package com.acme.invest.order.idempotency;

import com.acme.invest.order.idempotency.IdempotencyStore.AcquireResult;
import com.acme.invest.order.idempotency.IdempotencyStore.Key;
import com.acme.invest.order.idempotency.IdempotencyStore.RequestFingerprint;
import com.acme.invest.order.idempotency.IdempotencyStore.StoredResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Makes selected POST endpoints idempotent with an {@code Idempotency-Key} header
 * (IETF draft-ietf-httpapi-idempotency-key-header, still an Internet-Draft at the time of writing).
 * <p>
 * Flow per request:
 * <ol>
 *   <li>Require the header (400 if missing or malformed).</li>
 *   <li>Fingerprint the request: SHA-256 over method, path and raw body.</li>
 *   <li>Claim (principal, key) in the store: Acquired / Replay / InProgress (409) / Mismatch (422).</li>
 *   <li>If acquired: run the request, capture the response, then either store it (replayable outcomes)
 *       or release the key (transient outcomes the client should be allowed to retry).</li>
 * </ol>
 * Why a servlet filter and not an interceptor/AOP: it needs the raw request bytes and the final serialized
 * response (status, headers, body) exactly as the client saw them, so replays are byte-identical.
 * It must run AFTER the Spring Security filter chain, because the key is scoped by the authenticated principal.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    /** Not standardized; a common convention so clients and logs can tell a replay from a fresh execution. */
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Pattern KEY_FORMAT = Pattern.compile("^[\\x21-\\x7E]{8,255}$");   // visible ASCII
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final List<String> REPLAYED_HEADERS = List.of(HttpHeaders.CONTENT_TYPE, HttpHeaders.LOCATION, HttpHeaders.ETAG);

    private final IdempotencyStore store;
    private final ObjectMapper json;
    private final List<PathPattern> protectedPaths;
    private final Duration lease;
    private final Duration retention;

    public IdempotencyFilter(IdempotencyStore store, ObjectMapper json, List<String> protectedPaths,
                             Duration lease, Duration retention) {
        this.store = store;
        this.json = json;
        this.protectedPaths = protectedPaths.stream().map(PathPatternParser.defaultInstance::parse).toList();
        this.lease = lease;
        this.retention = retention;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return true;   // GET/PUT/DELETE are idempotent by HTTP semantics; only POST needs a key
        }
        var path = PathContainer.parsePath(request.getRequestURI().substring(request.getContextPath().length()));
        return protectedPaths.stream().noneMatch(p -> p.matches(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        var idemKey = request.getHeader(HEADER);
        if (idemKey == null || !KEY_FORMAT.matcher(idemKey).matches()) {
            writeProblem(response, 400, "idempotency-key-missing", "Idempotency-Key required",
                    "Send a unique Idempotency-Key header (a UUID is recommended) with every order creation.");
            return;
        }

        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            chain.doFilter(request, response);   // let security answer 401; nothing to scope the key to
            return;
        }

        var body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            writeProblem(response, 413, "payload-too-large", "Payload too large", "Request body exceeds 64 KiB");
            return;
        }

        var key = new Key(auth.getName(), idemKey);
        var fingerprint = new RequestFingerprint(request.getMethod(), request.getRequestURI(), sha256(request, body));

        switch (store.tryAcquire(key, fingerprint, lease, retention)) {
            case AcquireResult.Replay replay -> replay(response, replay.response());
            case AcquireResult.InProgress ignored -> {
                response.setHeader(HttpHeaders.RETRY_AFTER, "1");
                writeProblem(response, 409, "idempotency-key-in-use", "Request in progress",
                        "A request with this Idempotency-Key is still being processed. Retry shortly with the same key.");
            }
            case AcquireResult.Mismatch ignored -> writeProblem(response, 422, "idempotency-key-reused",
                    "Idempotency-Key reused", "This Idempotency-Key was already used for a different request. Use a new key.");
            case AcquireResult.Acquired ignored -> execute(new CachedBodyRequest(request, body), response, chain, key);
        }
    }

    private void execute(HttpServletRequest request, HttpServletResponse response, FilterChain chain, Key key)
            throws ServletException, IOException {
        var capturing = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, capturing);
        } catch (IOException | ServletException | RuntimeException e) {
            store.release(key);   // outcome unknown to the client: let it retry with the same key
            throw e;
        }
        try {
            int status = capturing.getStatus();
            if (isReplayable(status)) {
                Map<String, String> headers = new LinkedHashMap<>();
                REPLAYED_HEADERS.forEach(h -> {
                    var v = capturing.getHeader(h);
                    if (v != null) {
                        headers.put(h, v);
                    }
                });
                store.complete(key, new StoredResponse(status, headers, capturing.getContentAsByteArray()));
            } else {
                store.release(key);
            }
        } finally {
            capturing.copyBodyToResponse();   // never forget this, or the client receives an empty body
        }
    }

    /**
     * Which outcomes are "the answer" to this key and must be replayed identically:
     * - 2xx: the order was created.
     * - 422: a business rule rejected it (e.g. insufficient buying power). Replaying it is correct: the same
     *   request was evaluated and refused; a retry must not be re-evaluated later and suddenly succeed.
     * Everything else is released: 400/401/403 (nothing executed), 409/429 (transient), 5xx (unknown outcome,
     * the client should retry with the same key and the order uniqueness backstop protects us).
     */
    private static boolean isReplayable(int status) {
        return (status >= 200 && status < 300) || status == 422;
    }

    private void replay(HttpServletResponse response, StoredResponse stored) throws IOException {
        response.setStatus(stored.status());
        stored.headers().forEach(response::setHeader);
        response.setHeader(REPLAYED_HEADER, "true");
        response.getOutputStream().write(stored.body());
    }

    private void writeProblem(HttpServletResponse response, int status, String slug, String title, String detail)
            throws IOException {
        // We are outside the DispatcherServlet, so @RestControllerAdvice does not apply: build the
        // RFC 9457 body by hand with the same "type" base URI as ApiExceptionHandler.
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", "https://api.acme-invest.example/problems/" + slug);
        problem.put("title", title);
        problem.put("status", status);
        problem.put("detail", detail);
        response.setStatus(status);
        response.setContentType("application/problem+json");
        json.writeValue(response.getOutputStream(), problem);
    }

    private static String sha256(HttpServletRequest request, byte[] body) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            // Raw bytes, not a parsed object: {"a":1,"b":2} and {"b":2,"a":1} hash differently. Acceptable,
            // because a well-behaved client retries with the exact same bytes. If your clients re-serialize
            // on retry, canonicalize JSON (RFC 8785 JCS) before hashing.
            Stream.of(request.getMethod(), " ", request.getRequestURI(), "\n")
                    .forEach(s -> digest.update(s.getBytes(StandardCharsets.UTF_8)));
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Request wrapper that serves an already-read body, so the controller can read it again. */
    static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            var in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("async IO not supported");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            var charset = getCharacterEncoding() == null ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(getCharacterEncoding());
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
