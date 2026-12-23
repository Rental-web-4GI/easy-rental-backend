package com.yowyob.easyrental.kernel.domain;

import java.time.Instant;

/**
 * Session Kernel d'un propriétaire telle qu'elle est persistée : seul le refresh token (et le tenant
 * de l'espace) est conservé, le jeton d'accès étant renouvelé à la demande après un redémarrage.
 *
 * @param email            email local du propriétaire (clé, en minuscules)
 * @param refreshToken     refresh token Kernel en clair (l'adaptateur de persistance le chiffre)
 * @param tenantId         tenant de l'espace Kernel, ou {@code null} pour le tenant Rental
 * @param refreshExpiresAt échéance supposée du refresh token
 */
public record KernelOwnerSessionRecord(String email, String refreshToken, String tenantId, Instant refreshExpiresAt) {

    /** Jamais de jeton dans les journaux. */
    @Override
    public String toString() {
        return "KernelOwnerSessionRecord[tenantId=" + tenantId + ", refreshExpiresAt=" + refreshExpiresAt + "]";
    }
}
