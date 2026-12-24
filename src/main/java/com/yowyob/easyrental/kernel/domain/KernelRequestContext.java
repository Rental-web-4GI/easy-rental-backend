package com.yowyob.easyrental.kernel.domain;

import lombok.Builder;

import java.util.Optional;
import java.util.UUID;

/**
 * Per-request context propagated to kernel-core.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Builder(toBuilder = true)
public record KernelRequestContext(
        Optional<String> bearerToken,
        Optional<UUID> organizationId,
        Optional<UUID> agencyId,
        boolean anonymous,
        /*
         * Tenant Kernel à envoyer dans X-Tenant-Id à la place du tenant Rental configuré.
         * Renseigné quand le jeton est un jeton d'espace propriétaire (claim tid = tenant de l'espace).
         */
        Optional<String> tenantId,
        /*
         * Jeton (ou absence de jeton) d'une session utilisateur : jamais de repli sur le jeton
         * applicatif (compte de service), même si le bearer est vide ou refusé.
         */
        boolean userSession
) {

    /** Canonical constructor : normalise null → Optional.empty() sur tous les champs. */
    public KernelRequestContext {
        bearerToken = bearerToken != null ? bearerToken : Optional.empty();
        organizationId = organizationId != null ? organizationId : Optional.empty();
        agencyId = agencyId != null ? agencyId : Optional.empty();
        tenantId = tenantId != null ? tenantId.filter(value -> !value.isBlank()) : Optional.empty();
    }

    public static KernelRequestContext empty() {
        return new KernelRequestContext(Optional.empty(), Optional.empty(), Optional.empty(), false, Optional.empty(),
                false);
    }

    /**
     * Contexte explicitement anonyme : aucun bearer, aucun fallback sur le
     * token applicatif (compte de service). À utiliser pour les endpoints publics
     * d'auth (sign-up, login, discover-contexts) que Kernel refuse quand
     * ils sont appelés avec un Authorization non vide.
     */
    public static KernelRequestContext publicEndpoint() {
        return new KernelRequestContext(Optional.empty(), Optional.empty(), Optional.empty(), true, Optional.empty(),
                false);
    }

    /** Raccourci pour ne set que le bearer, org/agency restent Optional.empty(). */
    public static KernelRequestContext ofBearer(String token) {
        return new KernelRequestContext(Optional.ofNullable(token), Optional.empty(), Optional.empty(), false,
                Optional.empty(), false);
    }
}
