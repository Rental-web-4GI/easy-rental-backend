package com.yowyob.easyrental.kernel.infrastructure;

import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.shared.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Session Kernel du propriétaire exposée aux appels Kernel, et 401 quand elle a expiré.
 */
@ExtendWith(MockitoExtension.class)
class KernelContextWebFilterTest {

    private static final String JWT = "local-jwt";
    private static final String EMAIL = "owner@kmer-auto.cm";
    private static final String TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private KernelSessionStore store;

    private KernelContextWebFilter filter;
    private final AtomicReference<KernelRequestContext> seen = new AtomicReference<>();
    private final WebFilterChain chain = exchange -> KernelContextHolder.current()
            .doOnNext(seen::set)
            .then();

    @BeforeEach
    void setUp() {
        KernelClientProperties properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        filter = new KernelContextWebFilter(jwtUtil, store, properties);
        lenient().when(jwtUtil.validateToken(JWT)).thenReturn(true);
        lenient().when(jwtUtil.getUsernameFromToken(JWT)).thenReturn(EMAIL);
        lenient().when(jwtUtil.getRoleFromToken(JWT)).thenReturn("ORGANIZATION");
    }

    private static MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + JWT));
    }

    @Test
    void proprietaire_sessionRenouvelee_jetonEtTenantExposes() {
        when(store.freshSession(EMAIL)).thenReturn(Mono.just(
                new KernelSessionStore.OwnerSession("space-token", "refresh", TENANT)));

        StepVerifier.create(filter.filter(exchange("/api/agencies"), chain)).verifyComplete();

        assertThat(seen.get().bearerToken()).contains("space-token");
        assertThat(seen.get().tenantId()).contains(TENANT);
        assertThat(seen.get().userSession()).isTrue();
    }

    @Test
    void proprietaire_sessionExpiree_401SansAppelerLaSuite() {
        when(store.freshSession(EMAIL)).thenReturn(Mono.error(new KernelSessionExpiredException()));
        MockServerWebExchange exchange = exchange("/api/agencies");

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("Session Yowyob expirée");
        assertThat(seen.get()).isNull();
    }

    @Test
    void proprietaire_sansSession_401() {
        when(store.freshSession(EMAIL)).thenReturn(Mono.empty());
        MockServerWebExchange exchange = exchange("/api/org/auth/me");

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(seen.get()).isNull();
    }

    @Test
    void routesAuth_jamaisBloquees_niCompteDeService() {
        when(store.freshSession(EMAIL)).thenReturn(Mono.error(new KernelSessionExpiredException()));
        when(store.resolveTenantId(EMAIL)).thenReturn(Optional.empty());

        StepVerifier.create(filter.filter(exchange("/api/auth/refresh"), chain)).verifyComplete();

        assertThat(seen.get().bearerToken()).isEmpty();
        assertThat(seen.get().userSession()).isTrue();
    }

    @Test
    void kernelInjoignable_laRequeteContinueSansJetonDuCompteDeService() {
        when(store.freshSession(EMAIL)).thenReturn(Mono.error(new IllegalStateException("timeout")));
        when(store.resolveTenantId(EMAIL)).thenReturn(Optional.of(TENANT));

        StepVerifier.create(filter.filter(exchange("/api/agencies"), chain)).verifyComplete();

        assertThat(seen.get().bearerToken()).isEmpty();
        assertThat(seen.get().tenantId()).contains(TENANT);
        assertThat(seen.get().userSession()).isTrue();
    }

    @Test
    void personnelSansSession_inchange() {
        when(jwtUtil.getRoleFromToken(JWT)).thenReturn("STAFF");
        when(store.resolve(EMAIL)).thenReturn(Optional.empty());
        when(store.resolveTenantId(EMAIL)).thenReturn(Optional.empty());

        StepVerifier.create(filter.filter(exchange("/api/rentals"), chain)).verifyComplete();

        assertThat(seen.get().bearerToken()).isEmpty();
        assertThat(seen.get().userSession()).isFalse();
        verify(store, never()).freshSession(any());
    }

    @Test
    void jetonKernelDirect_transmisTelQuel() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/client/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer kernel-token"));
        when(jwtUtil.validateToken("kernel-token")).thenReturn(false);

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(seen.get().bearerToken()).contains("kernel-token");
        assertThat(seen.get().userSession()).isFalse();
    }
}
