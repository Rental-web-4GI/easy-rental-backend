package com.yowyob.easyrental.modules.onboarding.dto;

import java.util.List;

/**
 * État de l'inscription : {@code GET /api/owner-onboarding/status}.
 *
 * <p>{@code phone_code_pending} / {@code mfa_code_pending} (ajout au contrat) : un code a été
 * envoyé et le défi n'a pas expiré, l'assistant peut reprendre sur la saisie du code.</p>
 */
public record OnboardingStatusResponse(
        String kind,
        String nextStep,
        boolean phoneVerified,
        boolean businessActor,
        List<String> profileMissing,
        boolean mfaEnabled,
        OnboardingOrganizationSummary organization,
        String profileDeadline,
        String portalUrl,
        boolean phoneCodePending,
        boolean mfaCodePending) {
}
