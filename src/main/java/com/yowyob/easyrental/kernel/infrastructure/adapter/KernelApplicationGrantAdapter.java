package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Autorisations d'application (application grants) : une entreprise autorise Rental à agir pour
 * elle avec sa seule clé d'application.
 *
 * <ul>
 *   <li>{@link #grant} / {@link #revoke} : session du propriétaire (Bearer de son espace) ;</li>
 *   <li>{@link #mine()} : clé seule ({@code X-Client-Id}/{@code X-Api-Key}), aucun Authorization.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class KernelApplicationGrantAdapter {

    static final String MINE_PATH = "/api/application-grants/mine";

    private final KernelHttpPort kernelHttpPort;
    private final KernelClientProperties properties;

    /**
     * Entreprise qui a autorisé Rental.
     *
     * @param organizationId id Kernel de l'entreprise
     * @param tenantId espace Kernel de l'entreprise (peut être null)
     * @param permissions permissions accordées (vide si le Kernel ne les donne pas)
     */
    public record ApplicationGrant(UUID organizationId, String tenantId, List<String> permissions) {
    }

    /** {@code PUT /api/organizations/{kernelOrgId}/application-grants/{clientId}}. */
    public Mono<JsonNode> grant(UUID kernelOrgId, List<String> permissions, KernelRequestContext context) {
        return kernelHttpPort.put(grantPath(kernelOrgId), Map.of("permissions", permissions),
                organizationContext(kernelOrgId, context));
    }

    /** {@code DELETE /api/organizations/{kernelOrgId}/application-grants/{clientId}}. */
    public Mono<Void> revoke(UUID kernelOrgId, KernelRequestContext context) {
        return kernelHttpPort.delete(grantPath(kernelOrgId), organizationContext(kernelOrgId, context)).then();
    }

    /** {@code GET /api/application-grants/mine} avec la clé seule. */
    public Flux<ApplicationGrant> mine() {
        return kernelHttpPort.get(MINE_PATH, KernelRequestContext.publicEndpoint())
                .flatMapMany(data -> Flux.fromIterable(parseGrants(data)));
    }

    String grantPath(UUID kernelOrgId) {
        return "/api/organizations/" + kernelOrgId + "/application-grants/" + properties.getClientId();
    }

    private static KernelRequestContext organizationContext(UUID kernelOrgId, KernelRequestContext context) {
        return KernelRequestContext.builder()
                .bearerToken(context.bearerToken())
                .tenantId(context.tenantId())
                .userSession(context.userSession())
                .organizationId(Optional.of(kernelOrgId))
                .agencyId(context.agencyId())
                .build();
    }

    // ------------------------------------------------------------------ lecture défensive

    static List<ApplicationGrant> parseGrants(JsonNode data) {
        List<ApplicationGrant> grants = new ArrayList<>();
        for (JsonNode item : items(data)) {
            if (isInactive(item)) {
                continue;
            }
            UUID organizationId = parseUuid(firstText(item, "organizationId", "organization_id"));
            if (organizationId == null && item.path("organization").isObject()) {
                organizationId = parseUuid(firstText(item.get("organization"), "id", "organizationId"));
            }
            if (organizationId == null) {
                organizationId = parseUuid(firstText(item, "id"));
            }
            if (organizationId == null) {
                continue;
            }
            grants.add(new ApplicationGrant(organizationId, firstText(item, "tenantId", "tenant_id"),
                    permissions(item.path("permissions"))));
        }
        return grants;
    }

    private static Iterable<JsonNode> items(JsonNode data) {
        if (data == null || data.isNull() || data.isMissingNode()) {
            return List.of();
        }
        if (data.isArray()) {
            return data;
        }
        for (String field : List.of("items", "content", "grants", "organizations")) {
            if (data.path(field).isArray()) {
                return data.get(field);
            }
        }
        return data.isObject() ? List.of(data) : List.of();
    }

    private static boolean isInactive(JsonNode item) {
        String status = firstText(item, "status");
        if (status != null && ("REVOKED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status))) {
            return true;
        }
        JsonNode revokedAt = item.path("revokedAt");
        return !revokedAt.isMissingNode() && !revokedAt.isNull() && !revokedAt.asText("").isBlank();
    }

    private static List<String> permissions(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return values;
        }
        for (JsonNode permission : node) {
            String value = permission.isTextual() ? permission.asText()
                    : firstText(permission, "code", "permission", "name");
            if (value != null && !value.isBlank() && !values.contains(value)) {
                values.add(value);
            }
        }
        return values;
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.path(field);
            if (!value.isMissingNode() && !value.isNull() && value.isValueNode() && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        return null;
    }

    private static UUID parseUuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
