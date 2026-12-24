package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * Auth operations against kernel-core.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Component
@RequiredArgsConstructor
public class KernelAuthAdapter {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final WebClient kernelWebClient;
    private final KernelClientProperties properties;
    private final KernelHttpPort kernelHttpPort;

    public Mono<KernelLoginResult> login(String principal, String password) {
        return kernelWebClient.post()
                .uri("/api/auth/login")
                .headers(this::applyMachineHeaders)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("principal", principal, "password", password))
                .exchangeToMono(response -> readJsonBody(response)
                        .flatMap(body -> KernelResponseSupport.unwrapData(body)
                                .map(data -> {
                                    KernelLoginResult result = toLoginResult(data);
                                    if (result == null) {
                                        throw new ValidationException(
                                                "KERNEL_LOGIN_FAILED: Kernel login did not return an access token. "
                                                        + "Check kernel-core.credentials.env.");
                                    }
                                    return result;
                                })))
                .onErrorMap(this::mapLoginError);
    }

    /**
     * {@code POST /api/auth/discover-contexts} : liste les contextes (espaces) accessibles au compte.
     * Ne déclenche pas de MFA. Le principal doit être le nom d'utilisateur Kernel (avec un email,
     * le Kernel répond 401 et envoie un rappel d'identifiant par email).
     *
     * @return le bloc {@code data} ({@code selectionToken}, {@code contexts}…)
     */
    public Mono<JsonNode> discoverContexts(String principal, String password) {
        return kernelWebClient.post()
                .uri("/api/auth/discover-contexts")
                .headers(this::applyMachineHeaders)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("principal", principal, "password", password))
                .exchangeToMono(response -> readData(response, "KERNEL_DISCOVER_FAILED"))
                .onErrorMap(this::mapLoginError);
    }

    /**
     * {@code POST /api/auth/select-context} avec {@code X-Tenant-Id} = tenant du contexte choisi
     * (avec le tenant Rental, le Kernel répond sans jeton).
     *
     * @return jeton de l'espace, ou {@link KernelLoginResult#mfaRequired()} si le compte a le MFA (HTTP 202)
     */
    public Mono<KernelLoginResult> selectContext(String selectionToken, String contextId, String tenantId) {
        return kernelWebClient.post()
                .uri("/api/auth/select-context")
                .headers(headers -> applyMachineHeaders(headers, tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("selectionToken", selectionToken, "contextId", contextId))
                .exchangeToMono(response -> readData(response, "KERNEL_SELECT_CONTEXT_FAILED"))
                .map(data -> {
                    KernelLoginResult result = toLoginResult(data);
                    if (result == null) {
                        throw new ValidationException(
                                "KERNEL_SELECT_CONTEXT_FAILED: select-context sans jeton ni étape MFA");
                    }
                    return result;
                })
                .onErrorMap(this::mapLoginError);
    }

    /**
     * Convertit le bloc {@code data} d'une réponse d'authentification. Le jeton est dans
     * {@code data.session.*} (select-context, parfois confirmation MFA) ou directement dans {@code data.*}.
     *
     * @return {@code null} si la réponse ne contient ni jeton ni étape MFA
     */
    static KernelLoginResult toLoginResult(JsonNode data) {
        if (data == null || data.isNull() || data.isMissingNode()) {
            return null;
        }
        JsonNode session = data.path("session");
        JsonNode tokenNode = session.isObject() && resolveAccessToken(session) != null ? session : data;
        String accessToken = resolveAccessToken(tokenNode);
        if (accessToken == null) {
            String mfaToken = nonBlank(data, "mfaToken");
            if (mfaToken == null && session.isObject()) {
                mfaToken = nonBlank(session, "mfaToken");
            }
            if (mfaToken != null || "CONFIRM_MFA".equals(data.path("nextStep").asText())) {
                String channel = firstNonNull(nonBlank(data, "channel"), nonBlank(data, "mfaChannel"));
                return KernelLoginResult.mfaRequired(mfaToken, channel);
            }
            return null;
        }
        String refreshToken = nonBlank(tokenNode, "refreshToken");
        String username = firstNonNull(nonBlank(tokenNode, "username"), nonBlank(data, "username"));
        String email = firstNonNull(nonBlank(tokenNode, "email"), nonBlank(data, "email"));
        return KernelLoginResult.authenticated(accessToken, refreshToken, username, email);
    }

    private static String nonBlank(JsonNode node, String field) {
        String value = KernelResponseSupport.textOrNull(node, field);
        return value != null && !value.isBlank() ? value : null;
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }

    /**
     * Lit le bloc {@code data} d'une réponse Kernel. Erreur HTTP : seul le code d'erreur Kernel
     * remonte (jamais le corps complet, qui peut contenir des jetons).
     */
    private static Mono<JsonNode> readData(ClientResponse response, String errorCode) {
        int status = response.statusCode().value();
        return response.bodyToMono(JsonNode.class)
                .onErrorResume(ex -> Mono.empty())
                .defaultIfEmpty(MissingNode.getInstance())
                .flatMap(body -> {
                    if (status < 200 || status >= 300) {
                        String kernelCode = body.isObject() ? nonBlank(body, "errorCode") : null;
                        return Mono.error(new ValidationException(errorCode + ": HTTP " + status
                                + (kernelCode != null ? " " + kernelCode : "")));
                    }
                    if (body.isMissingNode() || body.isNull()) {
                        return Mono.error(new ValidationException(errorCode + ": réponse vide (HTTP " + status + ")"));
                    }
                    return KernelResponseSupport.unwrapData(body);
                });
    }

    /**
     * Lit le corps d'une réponse Kernel comme JSON, quel que soit son {@code Content-Type} (le Kernel
     * ou son proxy peut renvoyer une page d'erreur {@code text/plain} ou HTML). Corps JSON : renvoyé
     * tel quel, le traitement existant (unwrapData, codes d'erreur Kernel) s'applique. Corps illisible,
     * ou vide / non JSON objet sur un statut non-2xx : {@code KERNEL_UNAVAILABLE}. Corps vide sur 2xx :
     * {@link Mono#empty()}, comme le décodage JSON direct. Le corps n'apparaît jamais dans le message.
     */
    static Mono<JsonNode> readJsonBody(ClientResponse response) {
        int status = response.statusCode().value();
        boolean success = status >= 200 && status < 300;
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .flatMap(raw -> {
                    if (raw.isBlank()) {
                        return success ? Mono.<JsonNode>empty() : Mono.error(kernelUnavailable(status));
                    }
                    JsonNode body;
                    try {
                        body = JSON.readTree(raw);
                    } catch (JsonProcessingException ex) {
                        return Mono.error(kernelUnavailable(status));
                    }
                    if (body == null || (!success && !body.isContainerNode())) {
                        return Mono.error(kernelUnavailable(status));
                    }
                    return Mono.just(body);
                });
    }

    private static ValidationException kernelUnavailable(int status) {
        return new ValidationException("KERNEL_UNAVAILABLE: Le serveur Yowyob ne répond pas correctement (HTTP "
                + status + "). Réessayez dans un instant.");
    }

    private static String resolveAccessToken(JsonNode data) {
        String token = KernelResponseSupport.textOrNull(data, "accessToken");
        if (token == null) {
            token = KernelResponseSupport.textOrNull(data, "access_token");
        }
        return token != null && !token.isBlank() ? token : null;
    }

    private Throwable mapLoginError(Throwable ex) {
        String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        if (message.contains("timed out") || message.contains("Timeout")) {
            return new ValidationException(
                    "KERNEL_TIMEOUT: Connexion au kernel trop lente. Réessayez dans quelques secondes.");
        }
        return ex;
    }

    public Mono<KernelLoginResult> confirmMfa(String mfaToken, String code) {
        return confirmMfa(mfaToken, code, null);
    }

    /**
     * Confirme le code MFA. {@code tenantId} doit être le même que celui du select-context qui a
     * déclenché le MFA ({@code null} = tenant Rental configuré).
     */
    public Mono<KernelLoginResult> confirmMfa(String mfaToken, String code, String tenantId) {
        return kernelWebClient.post()
                .uri("/api/auth/login/mfa/confirm")
                .headers(headers -> applyMachineHeaders(headers, tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("mfaToken", mfaToken, "code", code))
                .exchangeToMono(response -> readJsonBody(response)
                        .flatMap(KernelResponseSupport::unwrapData)
                        .map(data -> {
                            KernelLoginResult result = toLoginResult(data);
                            if (result == null || result.mfaRequired()) {
                                throw new ValidationException(
                                        "KERNEL_MFA_REJECTED: le Kernel n'a pas renvoyé de jeton");
                            }
                            return result;
                        }));
    }

    public Mono<KernelLoginResult> refresh(String refreshToken) {
        return refresh(refreshToken, null);
    }

    /**
     * Renouvelle le jeton ({@code POST /api/auth/refresh}, sans MFA) ; {@code tenantId} = tenant de
     * l'espace du jeton ({@code null} = tenant Rental). Le résultat porte le nouveau refresh token
     * quand le Kernel le fait tourner.
     *
     * <p>Erreurs : refresh refusé (HTTP 400, 401, 403 : refresh token expiré ou révoqué) →
     * {@code KERNEL_REFRESH_REJECTED} ; autre échec → {@code KERNEL_REFRESH_FAILED}. Jamais de jeton
     * ni de corps de réponse dans le message.</p>
     */
    public Mono<KernelLoginResult> refresh(String refreshToken, String tenantId) {
        return kernelWebClient.post()
                .uri("/api/auth/refresh")
                .headers(headers -> applyMachineHeaders(headers, tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchangeToMono(response -> {
                    int status = response.statusCode().value();
                    if (status == 400 || status == 401 || status == 403) {
                        return response.releaseBody().then(Mono.error(
                                new ValidationException("KERNEL_REFRESH_REJECTED: HTTP " + status)));
                    }
                    return readData(response, "KERNEL_REFRESH_FAILED").map(data -> {
                        KernelLoginResult result = toLoginResult(data);
                        if (result == null || result.mfaRequired()) {
                            throw new ValidationException(
                                    "KERNEL_REFRESH_FAILED: Le refresh du token kernel a échoué.");
                        }
                        return result;
                    });
                });
    }

    public Mono<JsonNode> requestEmailVerification(KernelRequestContext context) {
        return kernelWebClient.post()
                .uri("/api/auth/email-verification/request")
                .headers(headers -> {
                    this.applyMachineHeaders(headers);
                    context.bearerToken().ifPresent(token -> headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token));
                })
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of())
                .exchangeToMono(response -> readJsonBody(response)
                        .flatMap(KernelResponseSupport::unwrapData));
    }

    public Mono<JsonNode> confirmEmailVerification(String verificationToken, KernelRequestContext context) {
        return kernelWebClient.post()
                .uri("/api/auth/email-verification/confirm")
                .headers(headers -> {
                    this.applyMachineHeaders(headers);
                    context.bearerToken().ifPresent(token -> headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token));
                })
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("verificationToken", verificationToken))
                .exchangeToMono(response -> readJsonBody(response)
                        .flatMap(KernelResponseSupport::unwrapData));
    }

    public Mono<JsonNode> getCurrentUser(KernelRequestContext context) {
        return kernelHttpPort.get("/api/users/me", context);
    }

    public Mono<JsonNode> signUp(Map<String, Object> payload) {
        // sign-up est un endpoint public : Kernel refuse (401 vide) si un
        // Authorization est envoyé. On utilise le contexte anonyme pour
        // empêcher le fallback sur le token applicatif.
        return kernelHttpPort.post("/api/auth/sign-up", payload, KernelRequestContext.publicEndpoint());
    }

    private void applyMachineHeaders(HttpHeaders headers) {
        applyMachineHeaders(headers, null);
    }

    /** En-têtes machine ; {@code tenantId} non vide remplace le tenant Rental dans X-Tenant-Id. */
    private void applyMachineHeaders(HttpHeaders headers, String tenantId) {
        if (properties.getClientId() == null || properties.getClientId().isBlank()
                || properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new ValidationException(
                    "KERNEL_NOT_CONFIGURED: kernel.client-id / kernel.api-key missing. "
                            + "Copy kernel-core.credentials.env and restart the backend.");
        }
        headers.set("X-Client-Id", properties.getClientId());
        headers.set("X-Api-Key", properties.getApiKey());
        headers.set("X-Tenant-Id", tenantId != null && !tenantId.isBlank() ? tenantId : properties.getTenantId());
    }
}
