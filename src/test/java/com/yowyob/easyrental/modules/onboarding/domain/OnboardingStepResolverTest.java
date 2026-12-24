package com.yowyob.easyrental.modules.onboarding.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OnboardingStepResolverTest {

    @Test
    void sansOrganisation_ordreTelephoneProfilOrganisation() {
        assertThat(OnboardingStepResolver.resolve(false, false, false, false, null)).isEqualTo(OnboardingStep.PHONE);
        assertThat(OnboardingStepResolver.resolve(false, true, true, false, null)).isEqualTo(OnboardingStep.PHONE);
        assertThat(OnboardingStepResolver.resolve(true, false, false, false, null))
                .isEqualTo(OnboardingStep.BUSINESS_PROFILE);
        assertThat(OnboardingStepResolver.resolve(true, true, false, false, null))
                .isEqualTo(OnboardingStep.ORGANIZATION);
        // MFA déjà actif ne dispense pas de créer l'organisation
        assertThat(OnboardingStepResolver.resolve(true, true, true, false, null))
                .isEqualTo(OnboardingStep.ORGANIZATION);
    }

    @Test
    void avecOrganisation_mfaPuisValidationPuisTermine() {
        assertThat(OnboardingStepResolver.resolve(true, true, false, true, "APPROVED")).isEqualTo(OnboardingStep.MFA);
        assertThat(OnboardingStepResolver.resolve(true, true, false, true, "PENDING_APPROVAL"))
                .isEqualTo(OnboardingStep.MFA);
        assertThat(OnboardingStepResolver.resolve(true, true, true, true, "PENDING_APPROVAL"))
                .isEqualTo(OnboardingStep.PENDING_APPROVAL);
        assertThat(OnboardingStepResolver.resolve(true, true, true, true, "APPROVED")).isEqualTo(OnboardingStep.DONE);
        assertThat(OnboardingStepResolver.resolve(true, true, true, true, null)).isEqualTo(OnboardingStep.DONE);
    }

    @Test
    void organisationCreeeSurLePortail_dispenseDuTelephone() {
        // Profil complet (businessActor = true) : le téléphone n'est plus redemandé une fois l'org créée.
        assertThat(OnboardingStepResolver.resolve(false, true, true, true, "APPROVED"))
                .isEqualTo(OnboardingStep.DONE);
    }

    @Test
    void resultatDeCreation_selonGouvernance() {
        assertThat(OrganizationCreationResult.fromGovernance("APPROVED")).isEqualTo(OrganizationCreationResult.CREATED);
        assertThat(OrganizationCreationResult.fromGovernance(null)).isEqualTo(OrganizationCreationResult.CREATED);
        assertThat(OrganizationCreationResult.fromGovernance("PENDING_APPROVAL"))
                .isEqualTo(OrganizationCreationResult.PENDING_APPROVAL);
        assertThat(OrganizationCreationResult.fromGovernance("REJECTED"))
                .isEqualTo(OrganizationCreationResult.PORTAL_REQUIRED);
    }

    @Test
    void refusDuKernel_renvoiVersLePortail() {
        assertThat(OrganizationCreationResult.isPortalRefusal(409, "BUSINESS_ACTOR_NOT_APPROVED")).isTrue();
        assertThat(OrganizationCreationResult.isPortalRefusal(403, "ORGANIZATION_OWNED_BY_SYSTEM_ADMIN")).isTrue();
        assertThat(OrganizationCreationResult.isPortalRefusal(403, "ORGANIZATION_ON_SYSTEM_TENANT")).isTrue();
        assertThat(OrganizationCreationResult.isPortalRefusal(403, null)).isTrue();
        assertThat(OrganizationCreationResult.isPortalRefusal(500, null)).isFalse();
        assertThat(OrganizationCreationResult.isPortalRefusal(429, null)).isFalse();
    }

    @Test
    void typeDeProprietaire() {
        assertThat(OwnerKind.parse(null)).isEqualTo(OwnerKind.ORGANIZATION);
        assertThat(OwnerKind.parse("freelance")).isEqualTo(OwnerKind.FREELANCE);
        assertThat(OwnerKind.FREELANCE.accountType()).isEqualTo("FREELANCE");
        assertThat(OwnerKind.ORGANIZATION.accountType()).isEqualTo("COMPANY");
        assertThat(OwnerKind.fromAccountType(null)).isEqualTo(OwnerKind.ORGANIZATION);
        assertThat(OwnerKind.fromAccountType("FREELANCE")).isEqualTo(OwnerKind.FREELANCE);
    }

    @Test
    void organisationExistanteMaisProfilIncomplet_retourAuProfil() {
        assertThat(OnboardingStepResolver.resolve(true, false, true, true, "APPROVED"))
                .isEqualTo(OnboardingStep.BUSINESS_PROFILE);
    }
}
