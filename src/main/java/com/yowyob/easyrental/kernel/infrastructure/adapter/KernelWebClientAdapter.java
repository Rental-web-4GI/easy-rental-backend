package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * WebClient adapter for kernel-core HTTP API.
 *
 * <p>Mode autorisations d'application ({@code kernel.app-grants-enabled=true}) : un appel qui n'est
 * ni anonyme, ni porté par une session utilisateur, et sans bearer part avec la seule clé de Rental
 * ({@code X-Client-Id}/{@code X-Api-Key}), l'espace de l'entreprise ({@code X-Tenant-Id}, résolu
 * depuis {@code organizations.kernel_tenant_id} si besoin) et {@code X-Organization-Id}, sans
 * Authorization. Le jeton du compte de service n'est plus jamais utilisé.</p>
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KernelWebClientAdapter implements KernelHttpPort {

    /** Message affiché quand le Kernel refuse un appel « clé seule » faute d'autorisation. */
    public static final String APP_GRANT_MISSING_MESSAGE = "Rental n'est pas autorisé à agir pour cette "
            + "entreprise. Le propriétaire doit l'autoriser dans Paramètres de l'organisation.";

    private static final Set<String> APP_GRANT_DENIAL_CODES = Set.of(
            "APPLICATION_GRANT_OUT_OF_SCOPE", "APPLICATION_GRANT_REQUIRED", "ACCESS_DENIED");

    private final WebClient kernelWebClient;
    private final KernelClientProperties properties;
    private final ObjectMapper objectMapper;
    private final KernelAppTokenProvider appTokenProvider;
    private final OrganizationRepositoryPort organizationRepository;

    @Override
    public Mono<JsonNode> get(String path, KernelRequestContext context) {
        return exchange("GET", path, null, context);
    }

    @Override
    public Mono<JsonNode> post(String path, Object body, KernelRequestContext context) {
        return exchange("POST", path, body, context);
    }

    @Override
    public Mono<JsonNode> put(String path, Object body, KernelRequestContext context) {
        return exchange("PUT", path, body, context);
    }

    @Override
    public Mono<JsonNode> patch(String path, Object body, KernelRequestContext context) {
        return exchange("PATCH", path, body, context);
    }

    @Override
    public Mono<JsonNode> delete(String path, KernelRequestContext context) {
        return exchange("DELETE", path, null, context);
    }

    @Override
    public Mono<JsonNode> post(String path, Map<String, Object> body, KernelRequestContext context) {
        return post(path, (Object) body, context);
    }

    private Mono<JsonNode> exchange(String method, String path, Object body, KernelRequestContext context) {
        boolean keyMode = isApplicationKeyCall(context);
        return resolveTenant(context, keyMode)
                .flatMap(effective -> sendRequest(method, path, body, effective)
                        .onErrorResume(WebClientResponseException.class,
                                ex -> retryWithFreshAppToken(ex, method, path, body, effective)))
                .flatMap(KernelResponseSupport::unwrapData)
                .onErrorMap(WebClientResponseException.class, ex -> mapHttpError(ex, keyMode))
                .onErrorMap(ex -> !(ex instanceof ValidationException), this::mapConnectionError);
    }

    /**
     * Appel « clé seule » : autorisations d'application actives, contexte ni anonyme ni session
     * utilisateur, et aucun bearer.
     */
    boolean isApplicationKeyCall(KernelRequestContext context) {
        return properties.isAppGrantsEnabled()
                && !context.anonymous()
                && !context.userSession()
                && context.bearerToken().isEmpty();
    }

    /**
     * En appel « clé seule », {@code X-Tenant-Id} doit être l'espace de l'entreprise : s'il manque,
     * on le lit dans {@code organizations.kernel_tenant_id} (par {@code kernel_organization_id}).
     */
    private Mono<KernelRequestContext> resolveTenant(KernelRequestContext context, boolean keyMode) {
        if (!keyMode || context.tenantId().isPresent() || context.organizationId().isEmpty()) {
            return Mono.just(context);
        }
        UUID kernelOrgId = context.organizationId().get();
        return organizationRepository.findByKernelOrganizationId(kernelOrgId)
                .flatMap(org -> Mono.justOrEmpty(org.getKernelTenantId()))
                .map(tenantId -> context.toBuilder().tenantId(java.util.Optional.of(tenantId.toString())).build())
                .onErrorResume(ex -> {
                    log.warn("[kernel-http] tenant de l'organisation Kernel {} non résolu : {}",
                            kernelOrgId, ex.getClass().getSimpleName());
                    return Mono.empty();
                })
                .defaultIfEmpty(context);
    }

    // Kernel n'autorise qu'une seule session app active par compte.
    // Si un autre process (curl externe, scheduled refresh, autre appel) obtient
    // un nouveau token, l'ancien est immédiatement invalidé → 401.
    // On force alors un refresh + retente une seule fois avec le token frais.
    // Désactivé en mode autorisations d'application (plus de jeton applicatif).
    private Mono<JsonNode> retryWithFreshAppToken(WebClientResponseException ex, String method, String path,
                                                  Object body, KernelRequestContext context) {
        // Jamais de repli sur le jeton applicatif pour un jeton d'espace propriétaire
        // (tenant surchargé) : on lirait les données du compte de service à sa place.
        boolean retryable = ex.getStatusCode().value() == 401
                && !properties.isAppGrantsEnabled()
                && !context.anonymous()
                && !context.userSession()
                && context.bearerToken().isPresent()
                && context.tenantId().isEmpty();
        if (!retryable) {
            return Mono.error(ex);
        }
        log.warn("[kernel-http] 401 on {} {} — refreshing app token and retrying once", method, path);
        return appTokenProvider.freshToken()
                .flatMap(freshToken -> {
                    if (freshToken.isEmpty()) {
                        return Mono.error(ex);
                    }
                    KernelRequestContext retryCtx = KernelRequestContext.builder()
                            .bearerToken(freshToken)
                            .organizationId(context.organizationId())
                            .agencyId(context.agencyId())
                            .build();
                    return sendRequest(method, path, body, retryCtx);
                });
    }

    private Mono<JsonNode> sendRequest(String method, String path, Object body, KernelRequestContext context) {
        WebClient.RequestBodySpec spec = kernelWebClient.method(org.springframework.http.HttpMethod.valueOf(method))
                .uri(path)
                .headers(headers -> applyHeaders(headers, context))
                .accept(MediaType.APPLICATION_JSON);

        if (body != null) {
            return spec.contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JsonNode.class);
        }
        return spec.retrieve().bodyToMono(JsonNode.class);
    }

    private Throwable mapConnectionError(Throwable ex) {
        if (ex instanceof ValidationException validationException) {
            return validationException;
        }
        String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        if (message.contains("timed out") || message.contains("Timeout")
                || message.contains("Connection refused")
                || message.contains("kernel-core")
                || message.contains(":443")) {
            return new ValidationException(
                    "KERNEL_UNAVAILABLE: Impossible de joindre le serveur kernel. Réessayez dans quelques secondes.");
        }
        return new ValidationException("KERNEL_ERROR: " + message);
    }

    private void applyHeaders(HttpHeaders headers, KernelRequestContext context) {
        headers.set("X-Client-Id", properties.getClientId());
        headers.set("X-Api-Key", properties.getApiKey());
        headers.set("X-Tenant-Id", context.tenantId().orElse(properties.getTenantId()));
        // Contexte explicitement anonyme (sign-up, login, discover-contexts) :
        // Kernel refuse ces endpoints publics si un Authorization est envoyé.
        if (context.anonymous()) {
            // no bearer, période.
        } else if (context.userSession()) {
            // Session utilisateur (propriétaire) : son jeton ou rien, jamais celui du compte de service.
            context.bearerToken().ifPresent(headers::setBearerAuth);
        } else if (properties.isAppGrantsEnabled()) {
            // Autorisations d'application : bearer fourni ou clé seule, jamais le compte de service.
            context.bearerToken().ifPresent(headers::setBearerAuth);
        } else {
            context.bearerToken()
                    .or(appTokenProvider::currentToken)
                    .ifPresent(token -> headers.setBearerAuth(token));
        }
        context.organizationId()
                .map(UUID::toString)
                .ifPresent(orgId -> headers.set("X-Organization-Id", orgId));
        context.agencyId()
                .map(UUID::toString)
                .ifPresent(agencyId -> headers.set("X-Agency-Id", agencyId));
    }

    private Throwable mapHttpError(WebClientResponseException ex, boolean keyMode) {
        String body = ex.getResponseBodyAsString();
        log.warn("[kernel-http] {} response — status={}, body={}",
                ex.getRequest() != null ? ex.getRequest().getURI() : "?",
                ex.getStatusCode(),
                body != null && body.length() > 2000 ? body.substring(0, 2000) + "..." : body);
        try {
            JsonNode node = objectMapper.readTree(body);
            String code = node.path("errorCode").asText("HTTP_" + ex.getStatusCode().value());
            if (keyMode && APP_GRANT_DENIAL_CODES.contains(code)) {
                return new ValidationException(code + ": " + APP_GRANT_MISSING_MESSAGE);
            }
            String message = node.hasNonNull("message")
                    ? node.get("message").asText()
                    : node.path("error").asText(ex.getStatusText());
            return new ValidationException(code + ": " + message);
        } catch (Exception parseError) {
            return new ValidationException("HTTP_" + ex.getStatusCode().value() + ": " + ex.getStatusText());
        }
    }
}
