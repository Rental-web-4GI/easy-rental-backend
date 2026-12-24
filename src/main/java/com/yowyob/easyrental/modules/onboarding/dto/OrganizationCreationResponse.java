package com.yowyob.easyrental.modules.onboarding.dto;

/**
 * Résultat de la création de l'organisation.
 *
 * @param result CREATED, PENDING_APPROVAL ou PORTAL_REQUIRED
 */
public record OrganizationCreationResponse(String result, OnboardingOrganizationSummary organization,
                                           String portalUrl) {
}
