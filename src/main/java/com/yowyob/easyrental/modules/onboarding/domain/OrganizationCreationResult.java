package com.yowyob.easyrental.modules.onboarding.domain;

import java.util.Locale;
import java.util.Set;

/** Issue de la création de l'organisation par l'API du Kernel. */
public enum OrganizationCreationResult {
    /** Organisation et siège créés, services souscrits, synchronisée en base. */
    CREATED,
    /** Créée, en attente de validation par l'admin plateforme. */
    PENDING_APPROVAL,
    /** Le Kernel refuse la création par l'API : il faut passer par le portail Yowyob. */
    PORTAL_REQUIRED;

    /** Codes d'erreur Kernel qui signifient « création par l'API refusée ». */
    static final Set<String> PORTAL_ERROR_CODES = Set.of(
            "BUSINESS_ACTOR_NOT_APPROVED",
            "ORGANIZATION_OWNED_BY_SYSTEM_ADMIN",
            "ORGANIZATION_ON_SYSTEM_TENANT");

    /** Résultat selon le {@code governanceStatus} renvoyé par le Kernel. */
    public static OrganizationCreationResult fromGovernance(String governanceStatus) {
        if (governanceStatus == null || governanceStatus.isBlank()) {
            return CREATED;
        }
        String status = governanceStatus.trim().toUpperCase(Locale.ROOT);
        if (status.equals("APPROVED") || status.equals("ACTIVE")) {
            return CREATED;
        }
        if (status.equals("REJECTED")) {
            return PORTAL_REQUIRED;
        }
        return PENDING_APPROVAL;
    }

    /**
     * Refus du Kernel qui renvoie vers le portail : codes connus, tout 403, ou une requête jugée
     * invalide (400 / 409 / 422) que l'utilisateur ne peut pas corriger depuis Rental.
     */
    public static boolean isPortalRefusal(int httpStatus, String errorCode) {
        if (errorCode != null && PORTAL_ERROR_CODES.contains(errorCode.toUpperCase(Locale.ROOT))) {
            return true;
        }
        return httpStatus == 403 || httpStatus == 400 || httpStatus == 409 || httpStatus == 422;
    }
}
