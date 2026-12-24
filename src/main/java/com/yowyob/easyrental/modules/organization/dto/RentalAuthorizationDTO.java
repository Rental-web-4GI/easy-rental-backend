package com.yowyob.easyrental.modules.organization.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Accès de Rental à l'entreprise Yowyob (autorisation d'application Kernel).
 * JSON en snake_case : {@code status}, {@code granted_at}, {@code permissions},
 * {@code required_permissions}, {@code kernel_linked}.
 *
 * @param status {@code NOT_GRANTED} (jamais autorisé), {@code GRANTED} ou {@code REVOKED}
 * @param grantedAt date de la dernière autorisation (null si jamais autorisé)
 * @param permissions permissions accordées à Rental (vide si aucune)
 * @param requiredPermissions permissions demandées par défaut par Rental
 * @param kernelLinked l'organisation est reliée à une entreprise Kernel (sinon rien n'est possible)
 */
public record RentalAuthorizationDTO(
        String status,
        LocalDateTime grantedAt,
        List<String> permissions,
        List<String> requiredPermissions,
        boolean kernelLinked
) {
}
