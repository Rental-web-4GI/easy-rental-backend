package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.AccountState;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.CreatedOrganization;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.OtpChallenge;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.ProfileReview;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpCommand;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpResult;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SpaceCreation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Appels Kernel de l'inscription propriétaire. Le Kernel est simulé par une {@code ExchangeFunction} :
 * aucun appel réseau.
 */
class KernelOwnerOnboardingAdapterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SYSTEM_TENANT = "11111111-1111-1111-1111-111111111111";
    private static final String SPACE_TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    private FakeKernel kernel;
    private KernelOwnerOnboardingAdapter adapter;
    private final Session system = Session.system("system-token");

    @BeforeEach
    void setUp() {
        kernel = new FakeKernel();
        KernelClientProperties properties = new KernelClientProperties();
        properties.setBaseUrl("http://kernel.test");
        properties.setClientId("client-test");
        properties.setApiKey("api-key-test");
        properties.setTenantId(SYSTEM_TENANT);
        WebClient webClient = WebClient.builder()
                .baseUrl("http://kernel.test")
                .exchangeFunction(kernel::exchange)
                .build();
        adapter = new KernelOwnerOnboardingAdapter(webClient, properties);
    }

    @Test
    void signUp_corpsAttenduSansAuthorization() throws Exception {
        kernel.on("/api/auth/sign-up", 201, """
                {"success":true,"data":{"username":"jean.dupont","email":"jean@gmail.com",
                 "status":"EMAIL_VERIFICATION_REQUIRED","yowyobEmail":"jean.dupont@yowyob.com",
                 "emailVerified":false}}""");

        SignUpResult result = adapter.signUp(new SignUpCommand("Jean", "Dupont", "jean.dupont", "jean@gmail.com",
                "Secret#2026x")).block();

        assertThat(result.username()).isEqualTo("jean.dupont");
        assertThat(result.yowyobEmail()).isEqualTo("jean.dupont@yowyob.com");
        assertThat(result.status()).isEqualTo("EMAIL_VERIFICATION_REQUIRED");
        assertThat(result.kernelUserId()).isNull();
        JsonNode body = JSON.readTree(kernel.body("/api/auth/sign-up"));
        assertThat(body.path("tenantId").asText()).isEqualTo(SYSTEM_TENANT);
        assertThat(body.path("accountType").asText()).isEqualTo("BUSINESS");
        assertThat(body.path("businessType").asText()).isEqualTo("RETAIL");
        assertThat(body.path("username").asText()).isEqualTo("jean.dupont");
        assertThat(body.path("firstName").asText()).isEqualTo("Jean");
        assertThat(kernel.header("/api/auth/sign-up", HttpHeaders.AUTHORIZATION)).isNull();
        assertThat(kernel.header("/api/auth/sign-up", "X-Tenant-Id")).isEqualTo(SYSTEM_TENANT);
        assertThat(kernel.header("/api/auth/sign-up", "X-Client-Id")).isEqualTo("client-test");
        assertThat(kernel.header("/api/auth/sign-up", "X-Api-Key")).isEqualTo("api-key-test");
    }

    @Test
    void erreurKernel_codeHttpEtCodeErreurSansCorps() {
        kernel.on("/api/auth/sign-up", 409, """
                {"success":false,"errorCode":"USER_ALREADY_EXISTS","message":"detail-secret"}""");

        StepVerifier.create(adapter.signUp(new SignUpCommand("J", "D", "j.d", "j@gmail.com", "x")))
                .expectErrorMatches(ex -> ex instanceof KernelCallException k
                        && k.httpStatus() == 409
                        && "USER_ALREADY_EXISTS".equals(k.errorCode())
                        && !k.getMessage().contains("detail-secret"))
                .verify();
    }

    @Test
    void successFalseDansUne200_estUneErreur() {
        kernel.on("/api/auth/mfa/enable", 200, """
                {"success":false,"errorCode":"MFA_ALREADY_ENABLED"}""");

        StepVerifier.create(adapter.enableMfa(system, "EMAIL"))
                .expectErrorMatches(ex -> ex instanceof KernelCallException k && k.httpStatus() == 200
                        && "MFA_ALREADY_ENABLED".equals(k.errorCode()))
                .verify();
    }

    @Test
    void delaiDepasse_timeout() {
        kernel.fail("/api/auth/sign-up", new TimeoutException("Did not observe any item within 150000ms"));

        StepVerifier.create(adapter.signUp(new SignUpCommand("J", "D", "j.d", "j@gmail.com", "x")))
                .expectErrorMatches(ex -> ex instanceof KernelCallException k && k.isTimeout())
                .verify();
    }

    @Test
    void telephone_demandeEtConfirmation() throws Exception {
        kernel.on("/api/auth/phone-verification/request", 200, """
                {"success":true,"data":{"deliveryMode":"SMS","challengeToken":"chal-1","codePreview":"123456",
                 "expiresInSeconds":300}}""");
        kernel.on("/api/auth/phone-verification/confirm", 200, """
                {"success":true,"data":{"phoneVerified":true}}""");

        OtpChallenge challenge = adapter.requestPhoneVerification(system, "+237690000000").block();
        adapter.confirmPhoneVerification(system, "chal-1", "123456").block();

        assertThat(challenge.challengeToken()).isEqualTo("chal-1");
        assertThat(challenge.expiresInSeconds()).isEqualTo(300);
        assertThat(challenge.toString()).doesNotContain("chal-1");
        JsonNode request = JSON.readTree(kernel.body("/api/auth/phone-verification/request"));
        assertThat(request.path("channel").asText()).isEqualTo("SMS");
        assertThat(request.path("recipient").asText()).isEqualTo("+237690000000");
        JsonNode confirm = JSON.readTree(kernel.body("/api/auth/phone-verification/confirm"));
        assertThat(confirm.path("challengeToken").asText()).isEqualTo("chal-1");
        assertThat(confirm.path("code").asText()).isEqualTo("123456");
        assertThat(kernel.header("/api/auth/phone-verification/request", HttpHeaders.AUTHORIZATION))
                .isEqualTo("Bearer system-token");
        assertThat(kernel.header("/api/auth/phone-verification/request", "X-Tenant-Id")).isEqualTo(SYSTEM_TENANT);
    }

    @Test
    void profilBusinessActor_428SiTelephoneNonVerifie() {
        kernel.on("/api/actors/onboarding", 428, """
                {"success":false,"errorCode":"PHONE_VERIFICATION_REQUIRED",
                 "message":"Vérifiez d'abord votre numéro de téléphone"}""");

        StepVerifier.create(adapter.createBusinessActor(system, Map.of("name", "Agence")))
                .expectErrorMatches(ex -> ex instanceof KernelCallException k && k.httpStatus() == 428)
                .verify();
    }

    @Test
    void profilBusinessActor_creationRenvoieLId() {
        kernel.on("/api/actors/onboarding", 201, """
                {"success":true,"data":{"id":"7c9e6679-7425-40de-944b-e07fc1f90ae7","status":"APPROVED"}}""");

        assertThat(adapter.createBusinessActor(system, Map.of("name", "Agence")).block())
                .isEqualTo("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    }

    @Test
    void monProfil_404DonneVide() {
        kernel.on("/api/actors/me", 404, """
                {"success":false,"errorCode":"BUSINESS_ACTOR_NOT_FOUND"}""");

        assertThat(adapter.myBusinessActor(system).block()).isEmpty();
    }

    @Test
    void monProfil_champsLus() {
        kernel.on("/api/actors/me", 200, """
                {"success":true,"data":{"id":"a-1","name":"Agence","businessId":"ER-1","isIndividual":false,
                 "contactPhone":"+237690000000","niu":"M0123","tradeRegistryNumber":null}}""");

        Optional<BusinessActorProfile> profile = adapter.myBusinessActor(system).block();

        assertThat(profile).isPresent();
        assertThat(profile.get().businessId()).isEqualTo("ER-1");
        assertThat(profile.get().niu()).isEqualTo("M0123");
        assertThat(profile.get().tradeRegistryNumber()).isNull();
        assertThat(profile.get().isIndividual()).isFalse();
    }

    @Test
    void compteCourant_etControleDeProfil() {
        kernel.on("/api/users/me", 200, """
                {"success":true,"data":{"phoneVerified":true,"mfaEnabled":false,
                 "businessActorId":"a-1","phoneNumber":"+237690000000"}}""");
        kernel.on("/api/profile-review/business-actor/me", 200, """
                {"success":true,"data":{"fields":[{"key":"niu","status":"MISSING"},{"key":"name","status":"PROVIDED"}],
                 "complete":false,"missingRequired":["NIU"],"deadlineAt":"2027-02-16T17:18:09Z","blocked":false}}""");

        AccountState account = adapter.currentAccount(system).block();
        ProfileReview review = adapter.businessActorReview(system).block();

        assertThat(account.phoneVerified()).isTrue();
        assertThat(account.mfaEnabled()).isFalse();
        assertThat(account.businessActorId()).isEqualTo("a-1");
        assertThat(review.fields()).hasSize(2);
        assertThat(review.missingRequired()).containsExactly("NIU");
        assertThat(review.deadlineAt()).isEqualTo("2027-02-16T17:18:09Z");
        assertThat(review.complete()).isFalse();
    }

    @Test
    void creationEspace_puisOrganisationAvecLeTenantDeLEspace() throws Exception {
        kernel.on("/api/auth/me/spaces", 201, """
                {"success":true,"message":"Nouvel espace créé","data":{"tenantId":"%s"}}""".formatted(SPACE_TENANT));
        kernel.on("/api/organizations", 201, """
                {"success":true,"data":{"id":"0b6f4f3e-55a4-4c55-a1c2-6a7d1b2c3d4e","shortName":"Rental K2",
                 "governanceStatus":"APPROVED"}}""");

        SpaceCreation space = adapter.createSpace(system, "Rental K2").block();
        Session spaceSession = new Session("space-token", null, SPACE_TENANT);
        CreatedOrganization org = adapter.createOrganization(spaceSession, Map.of("code", "RENTAL-K2-AB12")).block();

        assertThat(space.tenantId()).isEqualTo(SPACE_TENANT);
        assertThat(space.accessToken()).isNull();
        assertThat(JSON.readTree(kernel.body("/api/auth/me/spaces")).path("name").asText()).isEqualTo("Rental K2");
        assertThat(kernel.header("/api/auth/me/spaces", "X-Tenant-Id")).isEqualTo(SYSTEM_TENANT);
        assertThat(org.id()).isEqualTo("0b6f4f3e-55a4-4c55-a1c2-6a7d1b2c3d4e");
        assertThat(org.governanceStatus()).isEqualTo("APPROVED");
        assertThat(org.raw().path("shortName").asText()).isEqualTo("Rental K2");
        assertThat(kernel.header("/api/organizations", "X-Tenant-Id")).isEqualTo(SPACE_TENANT);
        assertThat(kernel.header("/api/organizations", HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer space-token");
    }

    @Test
    void mfa_activationEtConfirmation() throws Exception {
        kernel.on("/api/auth/mfa/enable", 200, """
                {"success":true,"data":{"challengeToken":"mfa-chal","expiresInSeconds":300}}""");
        kernel.on("/api/auth/mfa/confirm", 200, """
                {"success":true,"data":{"mfaEnabled":true}}""");

        OtpChallenge challenge = adapter.enableMfa(system, "EMAIL").block();
        adapter.confirmMfa(system, "mfa-chal", "654321").block();

        assertThat(challenge.challengeToken()).isEqualTo("mfa-chal");
        assertThat(JSON.readTree(kernel.body("/api/auth/mfa/enable")).path("channel").asText()).isEqualTo("EMAIL");
        assertThat(JSON.readTree(kernel.body("/api/auth/mfa/confirm")).path("code").asText()).isEqualTo("654321");
    }

    @Test
    void refreshSysteme_jetonDansSession() {
        kernel.on("/api/auth/refresh", 200, """
                {"success":true,"data":{"session":{"accessToken":"new-access","refreshToken":"new-refresh"}}}""");

        Session session = adapter.refreshSystemSession("old-refresh").block();

        assertThat(session.accessToken()).isEqualTo("new-access");
        assertThat(session.refreshToken()).isEqualTo("new-refresh");
        assertThat(session.tenantId()).isNull();
        assertThat(kernel.header("/api/auth/refresh", HttpHeaders.AUTHORIZATION)).isNull();
    }

    // ---------------------------------------------------------------- Kernel simulé

    private static final class FakeKernel {
        record Call(String path, HttpHeaders headers, String body) {
        }

        private final Map<String, Deque<Mono<ClientResponse>>> responses = new HashMap<>();
        private final List<Call> calls = new ArrayList<>();

        void on(String path, int status, String json) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(Mono.just(
                    ClientResponse.create(HttpStatus.valueOf(status))
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(json)
                            .build()));
        }

        void fail(String path, Throwable error) {
            responses.computeIfAbsent(path, k -> new ArrayDeque<>()).add(Mono.error(error));
        }

        synchronized Mono<ClientResponse> exchange(ClientRequest request) {
            String path = request.url().getPath();
            calls.add(new Call(path, request.headers(), readBody(request)));
            Deque<Mono<ClientResponse>> queue = responses.get(path);
            if (queue == null || queue.isEmpty()) {
                return Mono.error(new IllegalStateException("Appel Kernel inattendu : " + path));
            }
            return queue.poll();
        }

        synchronized Call first(String path) {
            return calls.stream().filter(c -> c.path().equals(path)).findFirst().orElseThrow();
        }

        String body(String path) {
            return first(path).body();
        }

        String header(String path, String name) {
            return first(path).headers().getFirst(name);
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
            return mock.getBodyAsString().defaultIfEmpty("").block();
        }
    }
}
