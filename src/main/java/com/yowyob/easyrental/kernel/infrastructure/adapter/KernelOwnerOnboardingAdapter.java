package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClientRequest;

/**
 * Appels Kernel de l'inscription d'un propriétaire (tâche 2.4 bis).
 *
 * <p>WebClient direct (et non {@code KernelHttpPort}) pour garder le code HTTP et le code d'erreur
 * Kernel (409, 428, 429… ont chacun un message pour l'utilisateur) et pour ne jamais se replier sur
 * le jeton applicatif : chaque appel porte le jeton du propriétaire, ou aucun (sign-up).</p>
 *
 * <p>Rien n'est journalisé du corps des requêtes ou des réponses (mots de passe, jetons, codes,
 * {@code challengeToken}, {@code codePreview}, numéros de téléphone).</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KernelOwnerOnboardingAdapter implements OwnerOnboardingKernelPort {

    static final long DEFAULT_OTP_TTL_SECONDS = 300;

    private final WebClient kernelWebClient;
    private final KernelClientProperties properties;

    @Override
    public Mono<SignUpResult> signUp(SignUpCommand command) {
        Map<String, Object> body = new HashMap<>();
        body.put("tenantId", properties.getTenantId());
        body.put("firstName", command.firstName());
        body.put("lastName", command.lastName());
        body.put("username", command.username());
        body.put("email", command.email());
        body.put("password", command.password());
        body.put("accountType", "BUSINESS");
        body.put("businessType", "RETAIL");
        // Endpoint public : aucun Authorization (le Kernel refuse sinon).
        return exchange("SIGN_UP", HttpMethod.POST, "/api/auth/sign-up", body, null,
                Duration.ofMillis(properties.getSignUpTimeoutMs()))
                .map(data -> new SignUpResult(
                        text(data, "username"),
                        text(data, "email"),
                        text(data, "yowyobEmail"),
                        text(data, "status"),
                        firstNonNull(text(data, "id"), text(data, "userId"))));
    }

    @Override
    public Mono<Session> refreshSystemSession(String refreshToken) {
        return exchange("REFRESH", HttpMethod.POST, "/api/auth/refresh", Map.of("refreshToken", refreshToken),
                null, null)
                .flatMap(data -> {
                    JsonNode tokens = data.path("session").isObject() ? data.path("session") : data;
                    String access = text(tokens, "accessToken");
                    if (access == null) {
                        return Mono.error(new KernelCallException("REFRESH", 200, "NO_TOKEN"));
                    }
                    return Mono.just(new Session(access, text(tokens, "refreshToken"), null));
                });
    }

    @Override
    public Mono<AccountState> currentAccount(Session session) {
        return exchange("CURRENT_ACCOUNT", HttpMethod.GET, "/api/users/me", null, session, null)
                .map(data -> new AccountState(
                        bool(data, "phoneVerified"),
                        bool(data, "mfaEnabled"),
                        text(data, "businessActorId"),
                        text(data, "phoneNumber")));
    }

    @Override
    public Mono<ProfileReview> businessActorReview(Session session) {
        return exchange("PROFILE_REVIEW", HttpMethod.GET, "/api/profile-review/business-actor/me", null,
                session, null)
                .map(KernelOwnerOnboardingAdapter::toProfileReview);
    }

    static ProfileReview toProfileReview(JsonNode data) {
        List<ReviewField> fields = new ArrayList<>();
        for (JsonNode field : data.path("fields")) {
            String key = text(field, "key");
            if (key != null) {
                fields.add(new ReviewField(key, text(field, "status")));
            }
        }
        List<String> missing = new ArrayList<>();
        for (JsonNode label : data.path("missingRequired")) {
            if (label.isTextual() && !label.asText().isBlank()) {
                missing.add(label.asText());
            }
        }
        return new ProfileReview(fields, data.path("complete").asBoolean(false), missing,
                text(data, "deadlineAt"), data.path("blocked").asBoolean(false));
    }

    @Override
    public Mono<Optional<BusinessActorProfile>> myBusinessActor(Session session) {
        return exchange("MY_BUSINESS_ACTOR", HttpMethod.GET, "/api/actors/me", null, session, null)
                .map(data -> data.isObject() && text(data, "id") != null
                        ? Optional.of(toBusinessActor(data))
                        : Optional.<BusinessActorProfile>empty())
                .onErrorResume(KernelCallException.class, ex -> ex.httpStatus() == 404
                        ? Mono.just(Optional.empty())
                        : Mono.error(ex));
    }

    private static BusinessActorProfile toBusinessActor(JsonNode data) {
        return new BusinessActorProfile(
                text(data, "id"),
                text(data, "name"),
                text(data, "businessId"),
                bool(data, "isIndividual"),
                text(data, "contactPhone"),
                text(data, "niu"),
                text(data, "tradeRegistryNumber"),
                text(data, "businessAddress"));
    }

    @Override
    public Mono<OtpChallenge> requestPhoneVerification(Session session, String phone) {
        return exchange("PHONE_REQUEST", HttpMethod.POST, "/api/auth/phone-verification/request",
                Map.of("channel", "SMS", "recipient", phone), session, null)
                .flatMap(data -> toChallenge("PHONE_REQUEST", data));
    }

    @Override
    public Mono<Void> confirmPhoneVerification(Session session, String challengeToken, String code) {
        return exchange("PHONE_CONFIRM", HttpMethod.POST, "/api/auth/phone-verification/confirm",
                Map.of("challengeToken", challengeToken, "code", code), session, null)
                .then();
    }

    @Override
    public Mono<String> createBusinessActor(Session session, Map<String, Object> payload) {
        return exchange("BUSINESS_ACTOR_CREATE", HttpMethod.POST, "/api/actors/onboarding", payload, session, null)
                .flatMap(data -> {
                    String id = text(data, "id");
                    return id != null
                            ? Mono.just(id)
                            : Mono.error(new KernelCallException("BUSINESS_ACTOR_CREATE", 200, "NO_ID"));
                });
    }

    @Override
    public Mono<Void> updateBusinessActor(Session session, Map<String, Object> payload) {
        return exchange("BUSINESS_ACTOR_UPDATE", HttpMethod.PUT, "/api/actors/me", payload, session, null).then();
    }

    @Override
    public Mono<SpaceCreation> createSpace(Session session, String name) {
        return exchange("SPACE_CREATE", HttpMethod.POST, "/api/auth/me/spaces", Map.of("name", name), session, null)
                .map(data -> {
                    JsonNode space = data.path("space").isObject() ? data.path("space") : data;
                    JsonNode tokens = data.path("session").isObject() ? data.path("session") : data;
                    return new SpaceCreation(
                            firstNonNull(text(space, "tenantId"), text(data, "tenantId")),
                            text(tokens, "accessToken"),
                            text(tokens, "refreshToken"));
                });
    }

    @Override
    public Mono<CreatedOrganization> createOrganization(Session spaceSession, Map<String, Object> payload) {
        return exchange("ORGANIZATION_CREATE", HttpMethod.POST, "/api/organizations", payload, spaceSession, null)
                .flatMap(data -> {
                    String id = text(data, "id");
                    if (id == null) {
                        return Mono.error(new KernelCallException("ORGANIZATION_CREATE", 200, "NO_ID"));
                    }
                    return Mono.just(new CreatedOrganization(id, text(data, "governanceStatus"), data));
                });
    }

    @Override
    public Mono<OtpChallenge> enableMfa(Session session, String channel) {
        return exchange("MFA_ENABLE", HttpMethod.POST, "/api/auth/mfa/enable", Map.of("channel", channel),
                session, null)
                .flatMap(data -> toChallenge("MFA_ENABLE", data));
    }

    @Override
    public Mono<Void> confirmMfa(Session session, String challengeToken, String code) {
        return exchange("MFA_CONFIRM", HttpMethod.POST, "/api/auth/mfa/confirm",
                Map.of("challengeToken", challengeToken, "code", code), session, null)
                .then();
    }

    // ------------------------------------------------------------------ HTTP

    private Mono<JsonNode> exchange(String operation, HttpMethod method, String path, Object body,
                                    Session session, Duration responseTimeout) {
        if (isBlank(properties.getClientId()) || isBlank(properties.getApiKey())) {
            return Mono.error(new KernelCallException(operation, 0, "NOT_CONFIGURED"));
        }
        WebClient.RequestBodySpec spec = kernelWebClient.method(method)
                .uri(path)
                .headers(headers -> applyHeaders(headers, session))
                .accept(MediaType.APPLICATION_JSON);
        if (responseTimeout != null) {
            // Remplace le délai global du client pour cette requête (sign-up : envoi d'email côté Kernel).
            spec = spec.httpRequest(request -> {
                Object nativeRequest = request.getNativeRequest();
                if (nativeRequest instanceof HttpClientRequest httpClientRequest) {
                    httpClientRequest.responseTimeout(responseTimeout);
                }
            });
        }
        WebClient.RequestHeadersSpec<?> request = body != null
                ? spec.contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                : spec;
        return request.exchangeToMono(response -> readData(response, operation))
                .onErrorMap(ex -> !(ex instanceof KernelCallException),
                        ex -> new KernelCallException(operation, 0, isTimeout(ex) ? "TIMEOUT" : "UNAVAILABLE"))
                .doOnError(KernelCallException.class, ex -> log.warn(
                        "[kernel-onboarding] {} refusé : HTTP {} {}", operation, ex.httpStatus(),
                        ex.errorCode() != null ? ex.errorCode() : ""));
    }

    private void applyHeaders(HttpHeaders headers, Session session) {
        headers.set("X-Client-Id", properties.getClientId());
        headers.set("X-Api-Key", properties.getApiKey());
        String tenant = session != null && !isBlank(session.tenantId()) ? session.tenantId() : properties.getTenantId();
        headers.set("X-Tenant-Id", tenant);
        if (session != null && !isBlank(session.accessToken())) {
            headers.setBearerAuth(session.accessToken());
        }
    }

    /** Bloc {@code data} ; erreur HTTP ou {@code success:false} → {@link KernelCallException}. */
    private static Mono<JsonNode> readData(ClientResponse response, String operation) {
        int status = response.statusCode().value();
        return response.bodyToMono(JsonNode.class)
                .onErrorResume(ex -> Mono.empty())
                .defaultIfEmpty(MissingNode.getInstance())
                .flatMap(body -> {
                    String errorCode = body.isObject() ? text(body, "errorCode") : null;
                    if (status < 200 || status >= 300) {
                        return Mono.error(new KernelCallException(operation, status, errorCode));
                    }
                    if (body.isObject() && body.has("success") && !body.path("success").asBoolean(true)) {
                        return Mono.error(new KernelCallException(operation, status, errorCode));
                    }
                    if (body.isObject() && body.hasNonNull("data")) {
                        return Mono.just(body.get("data"));
                    }
                    return Mono.just(body);
                });
    }

    private static Mono<OtpChallenge> toChallenge(String operation, JsonNode data) {
        String token = text(data, "challengeToken");
        if (token == null) {
            return Mono.error(new KernelCallException(operation, 200, "NO_CHALLENGE"));
        }
        long ttl = data.path("expiresInSeconds").asLong(DEFAULT_OTP_TTL_SECONDS);
        return Mono.just(new OtpChallenge(token, ttl > 0 ? ttl : DEFAULT_OTP_TTL_SECONDS));
    }

    private static boolean isTimeout(Throwable ex) {
        for (Throwable current = ex; current != null; current = current.getCause()) {
            String name = current.getClass().getSimpleName();
            String message = current.getMessage() != null ? current.getMessage() : "";
            if (name.contains("Timeout") || message.contains("timed out") || message.contains("Timeout")) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asText();
        return value.isBlank() ? null : value;
    }

    private static Boolean bool(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        JsonNode value = node.get(field);
        return value.isBoolean() ? value.asBoolean() : Boolean.valueOf(value.asText());
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
