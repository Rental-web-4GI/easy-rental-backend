package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider.SessionState;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider.Status;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelAppSessionEntity;
import com.yowyob.easyrental.kernel.domain.port.out.KernelAppSessionRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests du provider de jeton applicatif Kernel. Le Kernel est simulé par une
 * {@code ExchangeFunction} : aucun appel réseau réel.
 */
class KernelAppTokenProviderTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DISCOVER = "/api/auth/discover-contexts";
    private static final String SELECT = "/api/auth/select-context";
    private static final String CONFIRM = "/api/auth/login/mfa/confirm";
    private static final String REFRESH = "/api/auth/refresh";

    private FakeKernel kernel;
    private InMemorySessionRepository repository;
    private MutableClock clock;
    private KernelClientProperties properties;
    private KernelAppTokenProvider provider;

    @BeforeEach
    void setUp() {
        kernel = new FakeKernel();
        repository = new InMemorySessionRepository();
        clock = new MutableClock(Instant.parse("2026-12-16T10:00:00Z"));
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        properties.setBaseUrl("http://kernel.test");
        properties.setClientId("client-test");
        properties.setApiKey("api-key-test");
        properties.setTenantId("tenant-test");
        properties.setServiceAccountUsername("rental-service");
        properties.setServiceAccountPassword("secret-test");
        WebClient webClient = WebClient.builder()
                .baseUrl("http://kernel.test")
                .exchangeFunction(kernel::exchange)
                .build();
        provider = new KernelAppTokenProvider(webClient, properties, repository, clock);
    }

    // ---------------------------------------------------------------- sélection du contexte

    @Test
    void startup_choisitLeContextePlatform_sansOrganizationId() throws Exception {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-shared", "SHARED_SPACE"),
                context("ctx-platform", "PLATFORM")));
        kernel.on(SELECT, 200, """
                {"success":true,"data":{"session":{"accessToken":"access-1","refreshToken":"refresh-1",
                 "expiresInSeconds":900,"refreshExpiresInSeconds":86400}}}""");

        provider.initialize().block();

        JsonNode selectBody = JSON.readTree(kernel.bodyOf(SELECT, 0));
        assertThat(selectBody.path("contextId").asText()).isEqualTo("ctx-platform");
        assertThat(selectBody.has("organizationId")).isFalse();
        assertThat(kernel.calls(DISCOVER).get(0).headers().getFirst("X-Api-Key")).isEqualTo("api-key-test");
        assertThat(provider.getState().status()).isEqualTo(Status.READY);
        assertThat(provider.getState().contextId()).isEqualTo("ctx-platform");
        assertThat(provider.currentToken()).contains("access-1");
        assertThat(repository.saved().getRefreshToken()).isEqualTo("refresh-1");
    }

    @Test
    void sansContextePlatform_repliSurLePremier() throws Exception {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-a", "SHARED_SPACE"),
                context("ctx-b", "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-token-1"));

        provider.initialize().block();

        assertThat(JSON.readTree(kernel.bodyOf(SELECT, 0)).path("contextId").asText()).isEqualTo("ctx-a");
    }

    // ---------------------------------------------------------------- MFA

    @Test
    void select202ConfirmMfa_passeEnMfaRequired_sansJeton() {
        givenDiscoverThenMfa();

        provider.initialize().block();

        SessionState state = provider.getState();
        assertThat(state.status()).isEqualTo(Status.MFA_REQUIRED);
        assertThat(state.mfaPending()).isTrue();
        assertThat(state.mfaPendingSince()).isEqualTo(clock.instant());
        assertThat(provider.currentToken()).isEmpty();
        assertThat(repository.saved()).isNull();
        assertThat(kernel.count(DISCOVER)).isEqualTo(1);
        assertThat(kernel.count(SELECT)).isEqualTo(1);
    }

    @Test
    void enMfaRequired_niLeRefreshPlanifieNiFreshTokenNeRelancentDiscoverSelect() {
        givenDiscoverThenMfa();
        provider.initialize().block();

        for (int i = 0; i < 5; i++) {
            clock.advance(Duration.ofMinutes(10));
            provider.scheduledTick().block();
            StepVerifier.create(provider.freshToken())
                    .expectNext(Optional.empty())
                    .verifyComplete();
        }

        assertThat(kernel.count(DISCOVER)).isEqualTo(1);
        assertThat(kernel.count(SELECT)).isEqualTo(1);
        assertThat(kernel.totalCalls()).isEqualTo(2);
        assertThat(provider.getState().status()).isEqualTo(Status.MFA_REQUIRED);
    }

    @Test
    void confirmMfa_passeReady_etPersisteLaSession() throws Exception {
        givenDiscoverThenMfa();
        provider.initialize().block();
        kernel.on(CONFIRM, 200, """
                {"success":true,"data":{"accessToken":"access-mfa","refreshToken":"refresh-mfa",
                 "expiresInSeconds":900,"refreshExpiresInSeconds":604800,
                 "refreshExpiresAt":"2026-12-23T10:00:00Z"}}""");

        StepVerifier.create(provider.confirmMfa(" 123456 "))
                .assertNext(state -> {
                    assertThat(state.status()).isEqualTo(Status.READY);
                    assertThat(state.mfaPending()).isFalse();
                    assertThat(state.accessExpiresAt()).isEqualTo(clock.instant().plusSeconds(900));
                    assertThat(state.refreshExpiresAt()).isEqualTo(Instant.parse("2026-12-23T10:00:00Z"));
                })
                .verifyComplete();

        JsonNode confirmBody = JSON.readTree(kernel.bodyOf(CONFIRM, 0));
        assertThat(confirmBody.path("mfaToken").asText()).isEqualTo("mfa-token-1");
        assertThat(confirmBody.path("code").asText()).isEqualTo("123456");
        assertThat(provider.currentToken()).contains("access-mfa");
        KernelAppSessionEntity saved = repository.saved();
        assertThat(saved.getId()).isEqualTo(KernelAppSessionEntity.SESSION_ID);
        assertThat(saved.getRefreshToken()).isEqualTo("refresh-mfa");
        assertThat(saved.getAccessToken()).isEqualTo("access-mfa");
        assertThat(saved.getContextId()).isEqualTo("ctx-platform");
        assertThat(saved.getRefreshExpiresAt()).isEqualTo(Instant.parse("2026-12-23T10:00:00Z"));
    }

    @Test
    void confirmMfa_codeRefuse_erreurClaire_etMfaTokenConserve() {
        givenDiscoverThenMfa();
        provider.initialize().block();
        kernel.on(CONFIRM, 400, """
                {"success":false,"errorCode":"MFA_INVALID_CODE","message":"Invalid code"}""");

        StepVerifier.create(provider.confirmMfa("000000"))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(ValidationException.class);
                    assertThat(ex.getMessage()).contains("KERNEL_MFA_REJECTED").contains("HTTP 400")
                            .contains("MFA_INVALID_CODE");
                })
                .verify();

        assertThat(provider.getState().status()).isEqualTo(Status.MFA_REQUIRED);
        assertThat(provider.getState().mfaPending()).isTrue();
        assertThat(repository.saved()).isNull();
    }

    @Test
    void confirmMfa_sansCodeEnAttente_erreurClaire() {
        StepVerifier.create(provider.confirmMfa("123456"))
                .expectErrorSatisfies(ex -> assertThat(ex.getMessage()).contains("KERNEL_MFA_NOT_PENDING"))
                .verify();
        assertThat(kernel.totalCalls()).isZero();
    }

    @Test
    void requestMfa_relanceDiscoverSelect_puisAntiDoubleClic() {
        givenDiscoverThenMfa();
        provider.initialize().block();
        clock.advance(Duration.ofMinutes(5));
        givenDiscoverThenMfa();

        StepVerifier.create(provider.requestMfa())
                .assertNext(state -> assertThat(state.status()).isEqualTo(Status.MFA_REQUIRED))
                .verifyComplete();
        assertThat(kernel.count(SELECT)).isEqualTo(2);

        StepVerifier.create(provider.requestMfa())
                .expectErrorSatisfies(ex -> assertThat(ex.getMessage()).contains("KERNEL_MFA_COOLDOWN"))
                .verify();
        assertThat(kernel.count(SELECT)).isEqualTo(2);
    }

    // ---------------------------------------------------------------- refresh

    @Test
    void demarrageAvecSessionPersistee_utiliseLeRefreshToken_etPersisteLaRotation() {
        repository.store(persistedSession("refresh-old", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 200, """
                {"success":true,"data":{"accessToken":"access-new","refreshToken":"refresh-new",
                 "accessExpiresInSeconds":900,"refreshExpiresInSeconds":604800}}""");

        provider.initialize().block();

        assertThat(kernel.count(DISCOVER)).isZero();
        assertThat(kernel.count(SELECT)).isZero();
        assertThat(kernel.bodyOf(REFRESH, 0)).contains("refresh-old");
        assertThat(provider.getState().status()).isEqualTo(Status.READY);
        assertThat(provider.currentToken()).contains("access-new");
        assertThat(repository.saved().getRefreshToken()).isEqualTo("refresh-new");
        assertThat(repository.saved().getRefreshExpiresAt()).isEqualTo(clock.instant().plusSeconds(604800));
        assertThat(repository.saved().getContextId()).isEqualTo("ctx-platform");
    }

    @Test
    void refreshPlanifie_avantExpiration_utiliseRefresh_etPersisteLaRotation() {
        repository.store(persistedSession("refresh-1", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 200, refreshBody("access-2", "refresh-2"));
        provider.initialize().block();

        // Jeton encore valide 15 min : rien à faire.
        provider.scheduledTick().block();
        assertThat(kernel.count(REFRESH)).isEqualTo(1);

        // À moins de 2 min de l'expiration : refresh.
        clock.advance(Duration.ofMinutes(14));
        kernel.on(REFRESH, 200, refreshBody("access-3", "refresh-3"));
        provider.scheduledTick().block();

        assertThat(kernel.count(REFRESH)).isEqualTo(2);
        assertThat(kernel.bodyOf(REFRESH, 1)).contains("refresh-2");
        assertThat(provider.currentToken()).contains("access-3");
        assertThat(repository.saved().getRefreshToken()).isEqualTo("refresh-3");
        assertThat(kernel.count(DISCOVER)).isZero();
    }

    @Test
    void refresh401_effaceLaSession_passeMfaRequired_sansRelancerDiscoverSelect() {
        repository.store(persistedSession("refresh-1", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 200, refreshBody("access-2", "refresh-2"));
        provider.initialize().block();

        clock.advance(Duration.ofMinutes(14));
        kernel.on(REFRESH, 401, """
                {"success":false,"errorCode":"INVALID_REFRESH_TOKEN","message":"Refresh token revoked"}""");
        provider.scheduledTick().block();

        SessionState state = provider.getState();
        assertThat(state.status()).isEqualTo(Status.MFA_REQUIRED);
        assertThat(state.mfaPending()).isFalse();
        assertThat(repository.saved()).isNull();
        assertThat(provider.currentToken()).isEmpty();

        // Les ticks suivants et freshToken() ne déclenchent plus aucun appel.
        int before = kernel.totalCalls();
        clock.advance(Duration.ofMinutes(30));
        provider.scheduledTick().block();
        StepVerifier.create(provider.freshToken()).expectNext(Optional.empty()).verifyComplete();
        assertThat(kernel.totalCalls()).isEqualTo(before);
        assertThat(kernel.count(DISCOVER)).isZero();
        assertThat(kernel.count(SELECT)).isZero();
    }

    @Test
    void demarrageAvecRefresh401_passeMfaRequired_sansDiscover() {
        repository.store(persistedSession("refresh-revoked", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 401, "{\"success\":false}");

        provider.initialize().block();

        assertThat(provider.getState().status()).isEqualTo(Status.MFA_REQUIRED);
        assertThat(kernel.count(DISCOVER)).isZero();
        assertThat(repository.saved()).isNull();
    }

    @Test
    void freshToken_rendLeCacheSansAppel_puisRefreshQuandIlExpire() {
        repository.store(persistedSession("refresh-1", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 200, refreshBody("access-2", "refresh-2"));
        provider.initialize().block();

        StepVerifier.create(provider.freshToken()).expectNext(Optional.of("access-2")).verifyComplete();
        assertThat(kernel.count(REFRESH)).isEqualTo(1);

        clock.advance(Duration.ofMinutes(15));
        kernel.on(REFRESH, 200, refreshBody("access-3", "refresh-3"));
        StepVerifier.create(provider.freshToken()).expectNext(Optional.of("access-3")).verifyComplete();
        assertThat(kernel.count(REFRESH)).isEqualTo(2);
    }

    @Test
    void refreshErreurServeur_garderLaSession_etReessayerAuTickSuivant() {
        repository.store(persistedSession("refresh-1", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 503, "{}");

        provider.initialize().block();

        assertThat(provider.getState().status()).isEqualTo(Status.ERROR);
        assertThat(repository.saved().getRefreshToken()).isEqualTo("refresh-1");

        kernel.on(REFRESH, 200, refreshBody("access-2", "refresh-2"));
        provider.scheduledTick().block();
        assertThat(provider.getState().status()).isEqualTo(Status.READY);
        assertThat(kernel.count(DISCOVER)).isZero();
    }

    // ---------------------------------------------------------------- interrupteur

    @Test
    void integrationDesactivee_aucunAppelKernel() {
        properties.setIntegrationEnabled(false);
        repository.store(persistedSession("refresh-1", clock.instant().plus(Duration.ofDays(3))));

        provider.initialize().block();
        provider.scheduledTick().block();
        StepVerifier.create(provider.freshToken()).expectNext(Optional.empty()).verifyComplete();
        StepVerifier.create(provider.requestMfa())
                .expectErrorSatisfies(ex -> assertThat(ex.getMessage()).contains("KERNEL_DISABLED"))
                .verify();

        assertThat(kernel.totalCalls()).isZero();
        assertThat(provider.getState().status()).isEqualTo(Status.DISABLED);
    }

    @Test
    void modeAutorisationsApplication_neSeConnecteJamais_niDiscoverNiMfa() {
        properties.setAppGrantsEnabled(true);
        givenDiscoverThenMfa();

        provider.bootstrap();
        provider.initialize().block();
        provider.scheduledTick().block();
        StepVerifier.create(provider.freshToken()).expectNext(Optional.empty()).verifyComplete();
        StepVerifier.create(provider.requestMfa())
                .expectErrorSatisfies(ex -> assertThat(ex.getMessage()).startsWith("KERNEL_APP_GRANTS"))
                .verify();
        StepVerifier.create(provider.confirmMfa("123456"))
                .expectErrorSatisfies(ex -> assertThat(ex.getMessage()).startsWith("KERNEL_APP_GRANTS"))
                .verify();

        assertThat(kernel.totalCalls()).isZero();
        assertThat(provider.currentToken()).isEmpty();
        assertThat(provider.getState().status()).isEqualTo(Status.DISABLED);
    }

    @Test
    void modeAutorisationsApplication_jetonDejaEnCache_nestPlusRenvoye() {
        repository.store(persistedSession("refresh-old", clock.instant().plus(Duration.ofDays(3))));
        kernel.on(REFRESH, 200, refreshBody("access-new", "refresh-new"));
        provider.initialize().block();
        assertThat(provider.currentToken()).contains("access-new");
        int callsBefore = kernel.totalCalls();

        properties.setAppGrantsEnabled(true);

        assertThat(provider.currentToken()).isEmpty();
        StepVerifier.create(provider.freshToken()).expectNext(Optional.empty()).verifyComplete();
        clock.advance(Duration.ofHours(1));
        provider.scheduledTick().block();
        assertThat(kernel.totalCalls()).isEqualTo(callsBefore);
    }

    // ---------------------------------------------------------------- helpers

    private void givenDiscoverThenMfa() {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-shared", "SHARED_SPACE"),
                context("ctx-platform", "PLATFORM")));
        kernel.on(SELECT, 202, mfaBody("mfa-token-1"));
    }

    private static String context(String id, String kind) {
        return """
                {"contextId":"%s","tenantId":"t","userId":"u","actorId":"a","label":"%s","kind":"%s","organizations":[]}"""
                .formatted(id, id, kind);
    }

    private static String discoverBody(String... contexts) {
        return """
                {"success":true,"data":{"selectionToken":"sel-1","expiresInSeconds":300,"contexts":[%s]}}"""
                .formatted(String.join(",", contexts));
    }

    private static String mfaBody(String mfaToken) {
        return """
                {"success":true,"data":{"nextStep":"CONFIRM_MFA","mfaToken":"%s","mfaChannel":"EMAIL"}}"""
                .formatted(mfaToken);
    }

    private static String refreshBody(String access, String refresh) {
        return """
                {"success":true,"data":{"accessToken":"%s","refreshToken":"%s","tokenType":"Bearer",
                 "accessExpiresInSeconds":900,"refreshExpiresInSeconds":604800}}""".formatted(access, refresh);
    }

    private KernelAppSessionEntity persistedSession(String refreshToken, Instant refreshExpiresAt) {
        return KernelAppSessionEntity.builder()
                .id(KernelAppSessionEntity.SESSION_ID)
                .refreshToken(refreshToken)
                .refreshExpiresAt(refreshExpiresAt)
                .accessToken("access-old")
                .accessExpiresAt(clock.instant().minusSeconds(60))
                .contextId("ctx-platform")
                .updatedAt(clock.instant().minus(Duration.ofHours(1)))
                .build();
    }

    /** Kernel simulé : réponses en file par chemin, et journal des requêtes. */
    private static final class FakeKernel {
        record Call(String path, HttpHeaders headers, String body) {
        }

        private final Map<String, Deque<ClientResponse>> responses = new HashMap<>();
        private final List<Call> calls = new ArrayList<>();

        void on(String path, int status, String json) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(
                    ClientResponse.create(HttpStatus.valueOf(status))
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(json)
                            .build());
        }

        Mono<ClientResponse> exchange(ClientRequest request) {
            String path = request.url().getPath();
            synchronized (this) {
                calls.add(new Call(path, request.headers(), readBody(request)));
                Deque<ClientResponse> queue = responses.get(path);
                if (queue == null || queue.isEmpty()) {
                    return Mono.error(new IllegalStateException("Appel Kernel inattendu : " + path));
                }
                return Mono.just(queue.poll());
            }
        }

        synchronized List<Call> calls(String path) {
            return calls.stream().filter(c -> c.path().equals(path)).toList();
        }

        String bodyOf(String path, int index) {
            return calls(path).get(index).body();
        }

        int count(String path) {
            return calls(path).size();
        }

        synchronized int totalCalls() {
            return calls.size();
        }

        private static String readBody(ClientRequest request) {
            MockClientHttpRequest mock = new MockClientHttpRequest(request.method(), request.url());
            request.body().insert(mock, new BodyInserter.Context() {
                @Override
                public List<HttpMessageWriter<?>> messageWriters() {
                    return ExchangeStrategies.withDefaults().messageWriters();
                }

                @Override
                public Optional<ServerHttpRequest> serverRequest() {
                    return Optional.empty();
                }

                @Override
                public Map<String, Object> hints() {
                    return Map.of();
                }
            }).block();
            return mock.getBodyAsString().block();
        }
    }

    private static final class InMemorySessionRepository implements KernelAppSessionRepositoryPort {
        private KernelAppSessionEntity row;

        void store(KernelAppSessionEntity entity) {
            row = entity;
        }

        KernelAppSessionEntity saved() {
            return row;
        }

        @Override
        public Mono<KernelAppSessionEntity> findById(String id) {
            return row != null && row.getId().equals(id) ? Mono.just(row) : Mono.empty();
        }

        @Override
        public Mono<Void> upsert(KernelAppSessionEntity session) {
            return Mono.fromRunnable(() -> row = session);
        }

        @Override
        public Mono<Void> deleteById(String id) {
            return Mono.fromRunnable(() -> {
                if (row != null && row.getId().equals(id)) {
                    row = null;
                }
            });
        }
    }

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
