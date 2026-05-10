package com.apex.gateway.filter;

import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.security.Key;
import java.util.Collection;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

@Component
public class JwtAuthFilter extends AbstractGatewayFilterFactory<JwtAuthFilter.Config> {
    private static final Logger LOGGER = Logger.getLogger(JwtAuthFilter.class.getName());

    @Value("${jwt.secret}")
    private String secret;

    public JwtAuthFilter() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            ServerHttpRequest request = exchange.getRequest();
            String path = request.getPath().pathWithinApplication().value();
            if ("/api/auth/register".equals(path) || "/api/auth/login".equals(path)) {
                return chain.filter(exchange);
            }

            if (HttpMethod.GET.equals(request.getMethod())) {
                if ("/api/trainers/active".equals(path)
                        || path.startsWith("/api/trainers/classes")
                        || path.matches("/api/trainers/\\d+")
                        || "/api/payments/plans/active".equals(path)
                        || path.matches("/api/payments/member/[0-9]+/has-class-payment")
                        || path.matches("/api/payments/member/[0-9]+/last-class-payment-time")) {
                    return chain.filter(exchange);
                }
            }

            if (!request.getHeaders().containsKey(HttpHeaders.AUTHORIZATION)) {
                return onError(exchange, "Missing Authorization header", HttpStatus.UNAUTHORIZED);
            }

            String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return onError(exchange, "Invalid Authorization header format", HttpStatus.UNAUTHORIZED);
            }

            String token = authHeader.substring(7);

            try {
                Claims claims = Jwts.parserBuilder()
                        .setSigningKey(getSigningKey())
                        .build()
                        .parseClaimsJws(token)
                        .getBody();

                String username = claims.getSubject();
                String role = normalizeRoleClaim(claims);
                Object rawUserId = claims.get("userId");

                var builder = request.mutate()
                        .header("X-Auth-Username", username)
                        .header("X-Auth-Role", role);
                if (rawUserId instanceof Number n) {
                    builder.header("X-Auth-User-Id", String.valueOf(n.longValue()));
                } else if (rawUserId instanceof String s) {
                    try {
                        builder.header("X-Auth-User-Id", String.valueOf(Long.parseLong(s)));
                    } catch (NumberFormatException ignored) {}
                }

                ServerHttpRequest mutatedRequest = builder.build();

                LOGGER.log(Level.FINE, "[GATEWAY] Routing {0} {1} | user={2} role={3}",
                        new Object[]{request.getMethod(), request.getPath(), username, role});

                return chain.filter(exchange.mutate().request(mutatedRequest).build());

            } catch (ExpiredJwtException e) {
                LOGGER.log(Level.WARNING, "[GATEWAY] Expired token for path: {0}", request.getPath());
                return onError(exchange, "Token has expired", HttpStatus.UNAUTHORIZED);
            } catch (JwtException e) {
                LOGGER.log(Level.WARNING, "[GATEWAY] Invalid token for path: {0} - {1}",
                        new Object[]{request.getPath(), e.getMessage()});
                return onError(exchange, "Invalid token", HttpStatus.UNAUTHORIZED);
            }
        };
    }

    private static String normalizeRoleClaim(Claims claims) {
        Object raw = claims.get("role");
        if (raw == null) raw = claims.get("roles");
        if (raw == null) return "";

        String role;
        if (raw instanceof String s) {
            role = s.trim();
        } else if (raw instanceof Collection<?> c && !c.isEmpty()) {
            Object first = c.iterator().next();
            role = first == null ? "" : String.valueOf(first).trim();
        } else {
            role = String.valueOf(raw).trim();
        }

        role = role.toUpperCase(Locale.ROOT);
        return role.startsWith("ROLE_") ? role.substring("ROLE_".length()) : role;
    }

    private Mono<Void> onError(ServerWebExchange exchange, String message, HttpStatus status) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().add("Content-Type", "application/json");
        var buffer = response.bufferFactory()
                .wrap(("{\"error\":\"" + message + "\",\"status\":" + status.value() + "}").getBytes());
        return response.writeWith(Mono.just(buffer));
    }

    private Key getSigningKey() {
        return Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret));
    }

    public static class Config {
        // No additional config needed — token validation is always on
    }
}
