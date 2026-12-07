package com.paranoia.distributed;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class ApiSecurityConfiguration {
    @Bean
    @Profile("api")
    SecurityFilterChain apiSecurity(HttpSecurity http,
        @Value("${paranoia.security.api-token:}") String token,
        @Value("${server.address:127.0.0.1}") String bindAddress) throws Exception {
        http.csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        if (token.isBlank()) {
            if (!InetAddress.getByName(bindAddress).isLoopbackAddress()) {
                throw new IllegalStateException("An API token is required when the API binds outside loopback");
            }
            // Offline/local integration tests have no credential. The supplied Compose
            // deployment sets a token and publishes the API only on host loopback.
            http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        } else {
            byte[] expected = token.getBytes(StandardCharsets.UTF_8);
            http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                .requestMatchers("/api/**").authenticated()
                .anyRequest().denyAll());
            http.addFilterBefore(new BearerFilter(expected), AnonymousAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    @Profile("!api")
    SecurityFilterChain workerSecurity(HttpSecurity http) throws Exception {
        // The worker has no host-published port; Compose health and Prometheus
        // reach its actuator endpoints on the internal container network.
        return http.csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
    }

    private static final class BearerFilter extends OncePerRequestFilter {
        private final byte[] expected;

        private BearerFilter(byte[] expected) { this.expected = expected.clone(); }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
            if (!request.getRequestURI().startsWith("/api/")) {
                chain.doFilter(request, response);
                return;
            }
            String header = request.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ") ||
                !MessageDigest.isEqual(expected, header.substring(7).getBytes(StandardCharsets.UTF_8))) {
                response.setHeader("WWW-Authenticate", "Bearer");
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("local-operator", null,
                    List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"))));
            try {
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
