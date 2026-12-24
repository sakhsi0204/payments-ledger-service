package com.sakshigautam.ledger.security;

import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * TEMPORARY, until API keys arrive in build step 5: opens the API without a key so it can be tried
 * by hand. Only in the "local" profile, where the app also listens on this computer alone.
 */
@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalAccessConfig {

    private static final CurrentClient LOCAL_CLIENT =
            new CurrentClient(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));

    @Bean
    @Order(1)
    SecurityFilterChain openLocalApi(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/api/**")
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .anonymous(anonymous -> anonymous.principal(LOCAL_CLIENT))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .build();
    }

    /** Accounts need an owner. The stored hash is random, so no key matches it. */
    @Bean
    ApplicationRunner createLocalClient(JdbcTemplate jdbc) {
        return args -> jdbc.update("""
                insert into api_clients (id, name, key_hash, role)
                values (?, 'Local developer', encode(sha256(gen_random_uuid()::text::bytea), 'hex'), 'CLIENT')
                on conflict (id) do nothing""", LOCAL_CLIENT.id());
    }
}
