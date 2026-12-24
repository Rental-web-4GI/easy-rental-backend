package com.yowyob.easyrental.kernel.infrastructure;

import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.application.KernelSessionStore.OwnerSession;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.shared.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

/**
 * Captures bearer and org/agency headers for kernel delegation.
 *
 * <p>JWT local Rental : on expose la session Kernel associée (jeton + tenant de l'espace), jamais le
 * JWT local lui-même (le Kernel le refuse). Le jeton d'accès est renouvelé ici s'il expire dans
 * moins d'une minute ({@link KernelSessionStore#freshSession}).</p>
 *
 * <p>Propriétaire (rôle {@code ORGANIZATION}) en mode Kernel : sa session Rental n'a de sens
 * qu'avec sa session Kernel. Si celle-ci est absente ou expirée (refresh refusé), la requête reçoit
 * un 401 « Session Yowyob expirée » (le frontend revient alors à la connexion) au lieu de partir vers
 * le Kernel avec le jeton du compte de service. Les routes {@code /api/auth/**} (connexion, MFA,
 * renouvellement du JWT) ne sont pas bloquées.</p>
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KernelContextWebFilter implements WebFilter {

    private static final String OWNER_ROLE = "ORGANIZATION";
    private static final String AUTH_PATH_PREFIX = "/api/auth/";

    private final JwtUtil jwtUtil;
    private final KernelSessionStore kernelSessionStore;
    private final KernelClientProperties kernelProperties;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        Optional<String> bearer = Optional.empty();
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            bearer = Optional.of(authHeader.substring(7));
        }

        Optional<UUID> orgId = parseUuid(exchange.getRequest().getHeaders().getFirst("X-Organization-Id"));
        Optional<UUID> agencyId = parseUuid(exchange.getRequest().getHeaders().getFirst("X-Agency-Id"));

        boolean localJwt = bearer.map(jwtUtil::validateToken).orElse(false);
        if (!localJwt) {
            // Jeton Kernel fourni directement (ou aucun jeton).
            return proceed(exchange, chain, KernelRequestContext.builder()
                    .bearerToken(bearer).organizationId(orgId).agencyId(agencyId).build());
        }
        String token = bearer.get();
        String email = jwtUtil.getUsernameFromToken(token);
        if (email == null || email.isBlank()) {
            return proceed(exchange, chain, KernelRequestContext.builder()
                    .organizationId(orgId).agencyId(agencyId).build());
        }
        boolean owner = OWNER_ROLE.equalsIgnoreCase(jwtUtil.getRoleFromToken(token));
        if (!kernelProperties.isIntegrationEnabled() || !owner) {
            // Mode local, personnel, administrateur : pas de session Kernel propriétaire à renouveler
            // (ni lecture en base à chaque requête) ; session en mémoire éventuelle, comme avant.
            return proceed(exchange, chain, KernelRequestContext.builder()
                    .bearerToken(kernelSessionStore.resolve(email))
                    .tenantId(kernelSessionStore.resolveTenantId(email))
                    .organizationId(orgId).agencyId(agencyId).build());
        }
        boolean ownerSessionRequired = !exchange.getRequest().getPath().value().startsWith(AUTH_PATH_PREFIX);

        return kernelSessionStore.freshSession(email)
                .map(session -> Optional.of(ownerContext(session, orgId, agencyId)))
                .switchIfEmpty(Mono.fromSupplier(() -> ownerSessionRequired
                        ? Optional.<KernelRequestContext>empty()
                        : Optional.of(KernelRequestContext.builder()
                                .organizationId(orgId).agencyId(agencyId).build())))
                .onErrorResume(ex -> {
                    if (ex instanceof KernelSessionExpiredException) {
                        return Mono.just(ownerSessionRequired ? Optional.empty() : Optional.of(noSessionContext(
                                email, orgId, agencyId)));
                    }
                    // Kernel injoignable pendant le refresh : on continue sans jeton (l'appel Kernel
                    // échouera) mais sans jamais prendre celui du compte de service.
                    log.warn("[kernel-session] session Kernel non renouvelée pour cette requête : {}",
                            ex.getClass().getSimpleName());
                    return Mono.just(Optional.of(noSessionContext(email, orgId, agencyId)));
                })
                .flatMap(context -> context.isPresent()
                        ? proceed(exchange, chain, context.get())
                        : sessionExpired(exchange.getResponse()));
    }

    private static KernelRequestContext ownerContext(OwnerSession session, Optional<UUID> orgId,
                                                     Optional<UUID> agencyId) {
        return KernelRequestContext.builder()
                .bearerToken(Optional.of(session.accessToken()))
                .tenantId(Optional.ofNullable(session.tenantId()))
                .organizationId(orgId)
                .agencyId(agencyId)
                .userSession(true)
                .build();
    }

    private KernelRequestContext noSessionContext(String email, Optional<UUID> orgId, Optional<UUID> agencyId) {
        return KernelRequestContext.builder()
                .tenantId(kernelSessionStore.resolveTenantId(email))
                .organizationId(orgId)
                .agencyId(agencyId)
                .userSession(true)
                .build();
    }

    private static Mono<Void> proceed(ServerWebExchange exchange, WebFilterChain chain, KernelRequestContext ctx) {
        return chain.filter(exchange).contextWrite(Context.of(KernelContextHolder.CONTEXT_KEY, ctx));
    }

    /** 401 au format {@code ErrorResponse} ({@code status}, {@code message}). */
    private static Mono<Void> sessionExpired(ServerHttpResponse response) {
        if (response.isCommitted()) {
            return Mono.empty();
        }
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = ("{\"status\":401,\"message\":\"" + KernelSessionExpiredException.MESSAGE + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    private Optional<UUID> parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
