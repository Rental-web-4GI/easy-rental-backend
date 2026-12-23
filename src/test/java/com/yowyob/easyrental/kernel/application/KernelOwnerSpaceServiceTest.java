package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.Outcome;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.PendingSpaceMfa;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.SpaceLogin;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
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
 * Connexion du propriétaire dans son espace (tâche 2.2). Le Kernel est simulé par une
 * {@code ExchangeFunction} branchée sur le vrai {@link KernelAuthAdapter} : aucun appel réseau.
 */
class KernelOwnerSpaceServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DISCOVER = "/api/auth/discover-contexts";
    private static final String SELECT = "/api/auth/select-context";
    private static final String CONFIRM = "/api/auth/login/mfa/confirm";
    private static final String RENTAL_TENANT = "rental-tenant";
    private static final String SPACE_TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    private FakeKernel kernel;
    private MutableClock clock;
    private KernelOwnerSpaceService service;

    @BeforeEach
    void setUp() {
        kernel = new FakeKernel();
        clock = new MutableClock(Instant.parse("2026-12-23T10:00:00Z"));
        KernelClientProperties properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        properties.setBaseUrl("http://kernel.test");
        properties.setClientId("client-test");
        properties.setApiKey("api-key-test");
        properties.setTenantId(RENTAL_TENANT);
        WebClient webClient = WebClient.builder()
                .baseUrl("http://kernel.test")
                .exchangeFunction(kernel::exchange)
                .build();
        KernelAuthAdapter adapter = new KernelAuthAdapter(webClient, properties, Mockito.mock(KernelHttpPort.class));
        service = new KernelOwnerSpaceService(adapter, clock);
    }

    @Test
    void choisitLeContexteSharedSpace_etEnvoieLeTenantDeLEspaceAuSelect() throws Exception {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-platform", "11111111-1111-1111-1111-111111111111", "PLATFORM"),
                context("ctx-space", SPACE_TENANT, "SHARED_SPACE")));
        kernel.on(SELECT, 200, """
                {"success":true,"data":{"selectedTenantId":"%s","selectedOrganizationId":null,
                 "session":{"accessToken":"space-access","refreshToken":"space-refresh","expiresInSeconds":900,
                 "username":"fleetman.k2","email":"owner@gmail.com"}}}""".formatted(SPACE_TENANT));

        SpaceLogin login = service.openOwnerSpace("fleetman.k2", "secret", "owner@gmail.com").block();

        assertThat(login.outcome()).isEqualTo(Outcome.AUTHENTICATED);
        assertThat(login.tenantId()).isEqualTo(SPACE_TENANT);
        assertThat(login.result().accessToken()).isEqualTo("space-access");
        assertThat(login.result().refreshToken()).isEqualTo("space-refresh");
        assertThat(login.result().username()).isEqualTo("fleetman.k2");
        JsonNode discoverBody = JSON.readTree(kernel.bodyOf(DISCOVER, 0));
        assertThat(discoverBody.path("principal").asText()).isEqualTo("fleetman.k2");
        assertThat(kernel.header(DISCOVER, 0, "X-Tenant-Id")).isEqualTo(RENTAL_TENANT);
        JsonNode selectBody = JSON.readTree(kernel.bodyOf(SELECT, 0));
        assertThat(selectBody.path("contextId").asText()).isEqualTo("ctx-space");
        assertThat(selectBody.path("selectionToken").asText()).isEqualTo("sel-1");
        assertThat(kernel.header(SELECT, 0, "X-Tenant-Id")).isEqualTo(SPACE_TENANT);
        assertThat(kernel.header(SELECT, 0, "X-Api-Key")).isEqualTo("api-key-test");
    }

    @Test
    void plusieursEspaces_lePremierEstUtilise() throws Exception {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-space-1", SPACE_TENANT, "SHARED_SPACE"),
                context("ctx-space-2", "autre-tenant", "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-1"));

        SpaceLogin login = service.openOwnerSpace("fleetman.k2", "secret", null).block();

        assertThat(login.tenantId()).isEqualTo(SPACE_TENANT);
        assertThat(JSON.readTree(kernel.bodyOf(SELECT, 0)).path("contextId").asText()).isEqualTo("ctx-space-1");
    }

    @Test
    void sansSharedSpace_aucunSelect() {
        kernel.on(DISCOVER, 200, discoverBody(
                context("ctx-platform", "11111111-1111-1111-1111-111111111111", "PLATFORM")));

        SpaceLogin login = service.openOwnerSpace("fleetman.k2", "secret", null).block();

        assertThat(login.outcome()).isEqualTo(Outcome.NO_SPACE);
        assertThat(login.result()).isNull();
        assertThat(kernel.count(SELECT)).isZero();
    }

    @Test
    void select202_memoriseLeTenantEtLaConfirmationLeReutilise() {
        kernel.on(DISCOVER, 200, discoverBody(context("ctx-space", SPACE_TENANT, "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-1"));
        kernel.on(CONFIRM, 200, """
                {"success":true,"data":{"session":{"accessToken":"space-access","refreshToken":"r-1",
                 "email":"owner@gmail.com"}}}""");

        SpaceLogin login = service.openOwnerSpace("fleetman.k2", "secret", "owner@gmail.com").block();

        assertThat(login.outcome()).isEqualTo(Outcome.MFA_REQUIRED);
        assertThat(login.result().mfaToken()).isEqualTo("mfa-1");
        assertThat(login.result().mfaChannel()).isEqualTo("EMAIL");
        Optional<PendingSpaceMfa> pending = service.pendingMfa("mfa-1");
        assertThat(pending).isPresent();
        assertThat(pending.get().tenantId()).isEqualTo(SPACE_TENANT);
        assertThat(pending.get().loginEmail()).isEqualTo("owner@gmail.com");

        KernelLoginResult confirmed = service.confirmMfa("mfa-1", "123456", pending.get()).block();

        assertThat(confirmed.accessToken()).isEqualTo("space-access");
        assertThat(confirmed.email()).isEqualTo("owner@gmail.com");
        assertThat(kernel.header(CONFIRM, 0, "X-Tenant-Id")).isEqualTo(SPACE_TENANT);
        assertThat(service.pendingMfa("mfa-1")).isEmpty();
    }

    @Test
    void confirmation_jetonDirectementDansData() {
        kernel.on(DISCOVER, 200, discoverBody(context("ctx-space", SPACE_TENANT, "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-1"));
        kernel.on(CONFIRM, 200, """
                {"success":true,"data":{"accessToken":"direct-access","refreshToken":"r-2"}}""");

        service.openOwnerSpace("fleetman.k2", "secret", null).block();
        KernelLoginResult confirmed = service.confirmMfa("mfa-1", "123456",
                service.pendingMfa("mfa-1").orElseThrow()).block();

        assertThat(confirmed.accessToken()).isEqualTo("direct-access");
        assertThat(confirmed.refreshToken()).isEqualTo("r-2");
    }

    @Test
    void codeRefuse_leDefiResteEnAttente() {
        kernel.on(DISCOVER, 200, discoverBody(context("ctx-space", SPACE_TENANT, "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-1"));
        kernel.on(CONFIRM, 400, """
                {"success":false,"errorCode":"AUTH_MFA_INVALID_CODE","message":"Code invalide"}""");

        service.openOwnerSpace("fleetman.k2", "secret", null).block();
        PendingSpaceMfa pending = service.pendingMfa("mfa-1").orElseThrow();

        StepVerifier.create(service.confirmMfa("mfa-1", "000000", pending))
                .expectError(ValidationException.class)
                .verify();
        assertThat(service.pendingMfa("mfa-1")).isPresent();
    }

    @Test
    void defiExpireApresCinqMinutes() {
        kernel.on(DISCOVER, 200, discoverBody(context("ctx-space", SPACE_TENANT, "SHARED_SPACE")));
        kernel.on(SELECT, 202, mfaBody("mfa-1"));

        service.openOwnerSpace("fleetman.k2", "secret", null).block();
        clock.advance(Duration.ofMinutes(5).plusSeconds(1));

        assertThat(service.pendingMfa("mfa-1")).isEmpty();
        assertThat(service.pendingMfa("inconnu")).isEmpty();
    }

    @Test
    void discoverRefuse_erreurSansCorpsDeReponse() {
        kernel.on(DISCOVER, 401, """
                {"success":false,"errorCode":"AUTH_YOWYOB_IDENTITY_REMINDER_SENT","message":"secret-detail"}""");

        StepVerifier.create(service.openOwnerSpace("owner@gmail.com", "secret", null))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().contains("AUTH_YOWYOB_IDENTITY_REMINDER_SENT")
                        && !ex.getMessage().contains("secret-detail"))
                .verify();
        assertThat(kernel.count(SELECT)).isZero();
    }

    // ---------------------------------------------------------------- utilitaires

    private static String context(String id, String tenantId, String kind) {
        return """
                {"contextId":"%s","tenantId":"%s","userId":"u","actorId":"a","label":"%s","kind":"%s",
                 "organizations":[]}""".formatted(id, tenantId, id, kind);
    }

    private static String discoverBody(String... contexts) {
        return """
                {"success":true,"data":{"selectionToken":"sel-1","expiresInSeconds":300,"contexts":[%s]}}"""
                .formatted(String.join(",", contexts));
    }

    private static String mfaBody(String mfaToken) {
        return """
                {"success":true,"data":{"nextStep":"CONFIRM_MFA","mfaToken":"%s","channel":"EMAIL",
                 "expiresInSeconds":300}}""".formatted(mfaToken);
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

        String header(String path, int index, String name) {
            return calls(path).get(index).headers().getFirst(name);
        }

        int count(String path) {
            return calls(path).size();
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
}
