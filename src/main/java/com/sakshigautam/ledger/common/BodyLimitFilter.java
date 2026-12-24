package com.sakshigautam.ledger.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

/**
 * Stops reading a request body once it passes the limit, so huge requests can't use up the memory.
 * It counts the bytes that arrive, because a client can leave out the Content-Length header.
 */
@Component
class BodyLimitFilter extends OncePerRequestFilter {

    /** Far more than any real request needs; the longest is under 1 KB. */
    static final int MAX_BYTES = 64 * 1024;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(new ContentCachingRequestWrapper(request, MAX_BYTES) {
            @Override
            protected void handleContentOverflow(int limit) {
                throw new LedgerException(ErrorCode.REQUEST_TOO_LARGE,
                        "The request body can have at most " + limit + " bytes");
            }
        }, response);
    }
}
