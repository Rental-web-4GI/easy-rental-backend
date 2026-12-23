package com.yowyob.easyrental.kernel.application;

import com.yowyob.easyrental.kernel.domain.KernelOwnerSessionRecord;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.domain.port.out.KernelOwnerSessionRepositoryPort;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Renouvellement à la demande de la session Kernel du propriétaire ({@link KernelSessionStore}).
 */
@ExtendWith(MockitoExtension.class)
class KernelSessionStoreTest {

    private static final String EMAIL = "owner@kmer-auto.cm";
    private static final String TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    @Mock
    private KernelAuthAdapter authAdapter;
    @Mock
    private KernelOwnerSessionRepositoryPort repository;

    private MutableClock clock;
    private KernelSessionStore store;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-23T10:00:00Z"));
        store = new KernelSessionStore(authAdapter, repository, clock);
        lenient().when(repository.save(any())).thenReturn(Mono.empty());
        lenient().when(repository.delete(anyString())).thenReturn(Mono.empty());
        lenient().when(repository.find(anyString())).thenReturn(Mono.empty());
    }

    @Test
    void jetonValide_aucunRefresh() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);

        StepVerifier.create(store.freshSession(EMAIL))
                .assertNext(session -> {
                    assertThat(session.accessToken()).isEqualTo("access-1");
                    assertThat(session.tenantId()).isEqualTo(TENANT);
                })
                .verifyComplete();

        verify(authAdapter, never()).refresh(anyString(), any());
    }

    @Test
    void jetonExpire_refreshAvecLeTenant_nouveauxJetonsStockesEtPersistes() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);
        clock.advance(Duration.ofMinutes(20));
        when(authAdapter.refresh("refresh-1", TENANT))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("access-2", "refresh-2", null, null)));

        StepVerifier.create(store.freshSession(EMAIL))
                .assertNext(session -> {
                    assertThat(session.accessToken()).isEqualTo("access-2");
                    assertThat(session.refreshToken()).isEqualTo("refresh-2");
                    assertThat(session.tenantId()).isEqualTo(TENANT);
                })
                .verifyComplete();

        assertThat(store.resolve(EMAIL)).contains("access-2");
        assertThat(store.resolveRefreshToken(EMAIL)).contains("refresh-2");
        assertThat(store.resolveTenantId(EMAIL)).contains(TENANT);
        ArgumentCaptor<KernelOwnerSessionRecord> saved = ArgumentCaptor.forClass(KernelOwnerSessionRecord.class);
        verify(repository, times(2)).save(saved.capture());
        KernelOwnerSessionRecord last = saved.getValue();
        assertThat(last.email()).isEqualTo(EMAIL);
        assertThat(last.refreshToken()).isEqualTo("refresh-2");
        assertThat(last.tenantId()).isEqualTo(TENANT);
        assertThat(last.refreshExpiresAt()).isAfter(clock.instant().plus(Duration.ofDays(13)));
    }

    @Test
    void jetonProcheDeLExpiration_renouveleAvantUneMinute() {
        store.storeSession(EMAIL, "access-1", "refresh-1", null);
        // Jeton d'accès sans claim exp : 14 min supposées ; à 13 min 30, il reste moins de 60 s.
        clock.advance(Duration.ofMinutes(13).plusSeconds(30));
        when(authAdapter.refresh("refresh-1", null))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("access-2", "refresh-2", null, null)));

        StepVerifier.create(store.freshSession(EMAIL))
                .assertNext(session -> assertThat(session.accessToken()).isEqualTo("access-2"))
                .verifyComplete();
    }

    @Test
    void refreshConcurrent_uneSeuleRequeteAuKernel() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);
        clock.advance(Duration.ofMinutes(20));
        Sinks.One<KernelLoginResult> kernelResponse = Sinks.one();
        when(authAdapter.refresh("refresh-1", TENANT)).thenReturn(kernelResponse.asMono());

        AtomicReference<String> first = new AtomicReference<>();
        AtomicReference<String> second = new AtomicReference<>();
        store.freshSession(EMAIL).subscribe(session -> first.set(session.accessToken()));
        store.freshSession(EMAIL).subscribe(session -> second.set(session.accessToken()));
        kernelResponse.tryEmitValue(KernelLoginResult.authenticated("access-2", "refresh-2", null, null));

        assertThat(first.get()).isEqualTo("access-2");
        assertThat(second.get()).isEqualTo("access-2");
        verify(authAdapter, times(1)).refresh(anyString(), any());

        // Le refresh terminé, un appel suivant reprend le jeton stocké sans nouvelle requête.
        StepVerifier.create(store.freshSession(EMAIL))
                .assertNext(session -> assertThat(session.accessToken()).isEqualTo("access-2"))
                .verifyComplete();
        verify(authAdapter, times(1)).refresh(anyString(), any());
    }

    @Test
    void refreshRefuse_sessionEffacee_401() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);
        clock.advance(Duration.ofMinutes(20));
        when(authAdapter.refresh("refresh-1", TENANT))
                .thenReturn(Mono.error(new ValidationException("KERNEL_REFRESH_REJECTED: HTTP 401")));

        StepVerifier.create(store.freshSession(EMAIL))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(KernelSessionExpiredException.class);
                    assertThat(((KernelSessionExpiredException) ex).getStatus().value()).isEqualTo(401);
                    assertThat(ex.getMessage()).contains("Session Yowyob expirée");
                })
                .verify();

        assertThat(store.resolveRefreshToken(EMAIL)).isEmpty();
        assertThat(store.resolveTenantId(EMAIL)).isEmpty();
        verify(repository).delete(EMAIL);
        // Plus de session : l'appel suivant ne relance pas de refresh.
        StepVerifier.create(store.freshSession(EMAIL)).verifyComplete();
        verify(authAdapter, times(1)).refresh(anyString(), any());
    }

    @Test
    void kernelInjoignable_sessionConservee_erreurPropagee() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);
        clock.advance(Duration.ofMinutes(20));
        when(authAdapter.refresh("refresh-1", TENANT))
                .thenReturn(Mono.error(new ValidationException("KERNEL_REFRESH_FAILED: HTTP 503")));

        StepVerifier.create(store.freshSession(EMAIL))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().startsWith("KERNEL_REFRESH_FAILED"))
                .verify();

        assertThat(store.resolveRefreshToken(EMAIL)).contains("refresh-1");
        verify(repository, never()).delete(anyString());
    }

    @Test
    void refreshTokenEchu_sessionExpireeSansAppelAuKernel() {
        store.storeSession(EMAIL, "access-1", "refresh-1", TENANT);
        clock.advance(Duration.ofDays(15));

        StepVerifier.create(store.freshSession(EMAIL))
                .expectError(KernelSessionExpiredException.class)
                .verify();

        verify(authAdapter, never()).refresh(anyString(), any());
    }

    @Test
    void apresRedemarrage_sessionRelueEnBase_puisRenouvelee() {
        when(repository.find(EMAIL)).thenReturn(Mono.just(new KernelOwnerSessionRecord(EMAIL, "refresh-db", TENANT,
                clock.instant().plus(Duration.ofDays(10)))));
        when(authAdapter.refresh("refresh-db", TENANT))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("access-2", "refresh-2", null, null)));

        StepVerifier.create(store.freshSession("Owner@Kmer-Auto.cm"))
                .assertNext(session -> {
                    assertThat(session.accessToken()).isEqualTo("access-2");
                    assertThat(session.tenantId()).isEqualTo(TENANT);
                })
                .verifyComplete();

        assertThat(store.resolve(EMAIL)).contains("access-2");
    }

    @Test
    void sessionInconnue_vide() {
        StepVerifier.create(store.freshSession(EMAIL)).verifyComplete();
        verify(authAdapter, never()).refresh(anyString(), any());
    }

    @Test
    void sessionSansRefreshToken_pasPersistee_etExpireAvecLeJeton() {
        store.storeSession(EMAIL, "access-1", null, null);

        verify(repository, never()).save(any());
        clock.advance(Duration.ofMinutes(20));
        StepVerifier.create(store.freshSession(EMAIL))
                .expectError(KernelSessionExpiredException.class)
                .verify();
    }

    @Test
    void refreshDuTenantRental_recopieDansLEmplacementSysteme() {
        store.storeSession(EMAIL, "access-1", "refresh-1", null);
        store.storeSystemSession(EMAIL, "access-1", "refresh-1");
        clock.advance(Duration.ofMinutes(20));
        when(authAdapter.refresh("refresh-1", null))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("access-2", "refresh-2", null, null)));

        store.freshSession(EMAIL).block();

        assertThat(store.resolveSystemToken(EMAIL)).contains("access-2");
        assertThat(store.resolveSystemRefreshToken(EMAIL)).contains("refresh-2");
    }

    @Test
    void expirationLueDansLeClaimExpDuJwt() {
        Instant exp = clock.instant().plus(Duration.ofMinutes(5));
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"exp\":" + exp.getEpochSecond() + "}").getBytes(StandardCharsets.UTF_8));
        String jwt = "eyJhbGciOiJIUzI1NiJ9." + payload + ".signature";

        assertThat(KernelSessionStore.jwtExpiry(jwt)).contains(exp);
        assertThat(KernelSessionStore.jwtExpiry("opaque")).isEmpty();

        store.storeSession(EMAIL, jwt, "refresh-1", TENANT);
        clock.advance(Duration.ofMinutes(6));
        assertThat(store.resolve(EMAIL)).isEmpty();
        assertThat(store.resolveRefreshToken(EMAIL)).contains("refresh-1");
    }

    /** Horloge réglable pour simuler l'expiration. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
