package com.apex.member.config;

import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.Key;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, JwtTokenFilter jwtFilter) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Component
    static class JwtTokenFilter extends OncePerRequestFilter {
        private static final Logger LOGGER = Logger.getLogger(JwtTokenFilter.class.getName());

        @Value("${jwt.secret}")
        private String secret;

        @Override
        protected void doFilterInternal(@NonNull HttpServletRequest req,
                                        @NonNull HttpServletResponse res,
                                        @NonNull FilterChain chain) throws ServletException, IOException {
            String header = req.getHeader("Authorization");
            if (header != null && header.startsWith("Bearer ")) {
                try {
                    String token = header.substring(7);
                    Claims claims = Jwts.parserBuilder()
                            .setSigningKey(getKey())
                            .build()
                            .parseClaimsJws(token)
                            .getBody();

                    String username = claims.getSubject();
                    Long jwtUserId = null;
                    Object rawUid = claims.get("userId");
                    if (rawUid instanceof Number n) {
                        jwtUserId = n.longValue();
                    } else if (rawUid instanceof String s) {
                        try {
                            jwtUserId = Long.parseLong(s);
                        } catch (NumberFormatException ignored) {}
                    }
                    req.setAttribute("jwtUserId", jwtUserId);

                    String roleNorm = normalizeRoleClaim(claims);
                    if (username != null && roleNorm != null
                            && SecurityContextHolder.getContext().getAuthentication() == null) {
                        var auth = new UsernamePasswordAuthenticationToken(
                                username, null,
                                List.of(new SimpleGrantedAuthority("ROLE_" + roleNorm)));
                        SecurityContextHolder.getContext().setAuthentication(auth);
                    }
                } catch (JwtException e) {
                    LOGGER.log(Level.WARNING, "JWT validation failed: {0}", e.getMessage());
                }
            }
            chain.doFilter(req, res);
        }

        private static String normalizeRoleClaim(Claims claims) {
            Object raw = claims.get("role");
            if (raw == null) {
                raw = claims.get("roles");
            }
            if (raw == null) {
                return null;
            }
            String s;
            if (raw instanceof String) {
                s = ((String) raw).trim();
            } else if (raw instanceof Collection<?> c && !c.isEmpty()) {
                Object first = c.iterator().next();
                s = first != null ? String.valueOf(first).trim() : "";
            } else {
                s = String.valueOf(raw).trim();
            }
            if (s.isEmpty()) {
                return null;
            }
            String upper = s.toUpperCase(Locale.ROOT);
            return upper.startsWith("ROLE_") ? upper.substring("ROLE_".length()) : upper;
        }

        private Key getKey() {
            return Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
        }
    }
}
