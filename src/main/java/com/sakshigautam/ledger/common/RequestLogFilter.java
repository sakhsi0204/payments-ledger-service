package com.sakshigautam.ledger.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives each request an ID, which is on every log line the request causes and in its response, and
 * logs one line per request. It runs before security, so refused requests are logged too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLogFilter extends OncePerRequestFilter {

    public static final String CLIENT_ID = "clientId";
    static final String REQUEST_ID = "requestId";
    static final String HEADER = "X-Request-Id";

    /** Callers can send their own ID, but it must not be able to fill up or fake the logs. */
    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String sent = request.getHeader(HEADER);
        String id = sent != null && ALLOWED.matcher(sent).matches() ? sent : UUID.randomUUID().toString();
        response.setHeader(HEADER, id);
        MDC.put(REQUEST_ID, id);
        long start = System.nanoTime();
        int status = 500;   // unless the request ends normally
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            // Health checks and metrics are fetched every few seconds and would drown out the rest.
            if (!request.getRequestURI().startsWith("/actuator/") && !request.getRequestURI().equals("/console/metrics")) {
                // Without the query string or the body, and never the API key.
                log.info("{} {} -> {} in {} ms", request.getMethod(), request.getRequestURI(), status,
                        (System.nanoTime() - start) / 1_000_000);
            }
            MDC.remove(REQUEST_ID);
            MDC.remove(CLIENT_ID);
        }
    }
}
