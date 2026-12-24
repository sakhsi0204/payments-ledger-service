package com.sakshigautam.ledger.security;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import com.sakshigautam.ledger.common.RequestLogFilter;
import com.sakshigautam.ledger.security.ApiKeys.KeyOwner;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Signs a request in by its X-API-Key header. With a missing or unknown key the request simply
 * stays anonymous, and the access rules then refuse it. A client over its rate limit is stopped here,
 * before its request does any work.
 */
class ApiKeyFilter extends OncePerRequestFilter {

    static final String HEADER = "X-API-Key";

    private final ApiKeys keys;
    private final RateLimiter limiter;
    private final HandlerExceptionResolver errors;

    ApiKeyFilter(ApiKeys keys, RateLimiter limiter, HandlerExceptionResolver errors) {
        this.keys = keys;
        this.limiter = limiter;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        Optional<KeyOwner> owner = key == null || key.isBlank() ? Optional.empty() : keys.findOwner(key);
        if (owner.isPresent()) {
            CurrentClient client = owner.get().client();
            MDC.put(RequestLogFilter.CLIENT_ID, client.id().toString());
            Duration wait = limiter.tryRequest(client.id(), owner.get().requestsPerMinute());
            if (wait.isPositive()) {
                refuse(request, response, wait);
                return;
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(client, null,
                    AuthorityUtils.createAuthorityList("ROLE_" + client.role())));
            SecurityContextHolder.setContext(context);
        }
        chain.doFilter(request, response);
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, Duration wait) {
        long seconds = wait.plusMillis(999).toSeconds();   // rounded up, so that waiting this long is enough
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        errors.resolveException(request, response, null, new LedgerException(ErrorCode.RATE_LIMITED,
                "Too many requests with this API key; try again in " + seconds + " s"));
    }
}
