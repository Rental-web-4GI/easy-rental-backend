package com.yowyob.easyrental.modules.onboarding.dto;

import java.util.UUID;

/**
 * Organisation du propriétaire dans l'état de l'inscription.
 *
 * @param id               id local (Rental) de l'organisation, ou id Kernel si elle n'est pas encore en base
 * @param status           statut local (ACTIVE, SUSPENDED…)
 * @param governanceStatus statut de validation Kernel (APPROVED, PENDING_APPROVAL…)
 */
public record OnboardingOrganizationSummary(UUID id, String name, String status, String governanceStatus) {
}
