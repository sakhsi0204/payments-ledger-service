package com.sakshigautam.ledger.security;

import com.sakshigautam.ledger.common.ErrorCode;
import com.sakshigautam.ledger.common.LedgerException;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Who may call what. Everything is closed by default; only the health check, the front page and
 * the API docs are public. Whether a client owns an account is checked in the services, which load the account.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final String ADMIN = ClientRole.ADMIN.name();

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, ApiKeys keys, RateLimiter limiter,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        // Lets Spring show the real error instead of replacing it with a 401.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/console/**").permitAll()
                        .requestMatchers("/swagger-ui", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/deposits", "/api/v1/accounts/*/freeze",
                                "/api/v1/accounts/*/unfreeze", "/api/v1/accounts/*/close",
                                "/api/v1/transfers/*/reverse").hasRole(ADMIN)
                        .requestMatchers("/api/v1/admin/**", "/actuator/**").hasRole(ADMIN)
                        .anyRequest().authenticated())
                .addFilterBefore(new ApiKeyFilter(keys, limiter, errors), AnonymousAuthenticationFilter.class)
                // No cookies or sessions: each request must prove who it is, so CSRF doesn't apply.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(unauthenticated(errors))
                        .accessDeniedHandler(forbidden(errors)))
                .build();
    }

    /** Spring Security blocks suspicious URLs (such as ones containing ";") before anything else runs. */
    @Bean
    RequestRejectedHandler blockedUrl(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        return (request, response, exception) -> errors.resolveException(request, response, null,
                new LedgerException(ErrorCode.VALIDATION_FAILED, "The URL is not valid"));
    }

    /** Security runs before the controllers, so it hands its error to the shared error handler. */
    private static AuthenticationEntryPoint unauthenticated(HandlerExceptionResolver errors) {
        return (request, response, exception) -> errors.resolveException(request, response, null,
                new LedgerException(ErrorCode.UNAUTHENTICATED, "A valid API key is required"));
    }

    private static AccessDeniedHandler forbidden(HandlerExceptionResolver errors) {
        return (request, response, exception) -> errors.resolveException(request, response, null,
                new LedgerException(ErrorCode.FORBIDDEN, "This needs an admin API key"));
    }
}
