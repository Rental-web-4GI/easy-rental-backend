package com.yowyob.easyrental.modules.onboarding.domain;

/**
 * Calcule l'étape suivante de l'inscription (fonction pure).
 *
 * <ul>
 *   <li>Sans organisation Kernel : Téléphone → Profil professionnel → Organisation.</li>
 *   <li>Avec organisation : Double authentification, puis attente de validation si
 *       l'organisation n'est pas approuvée, sinon terminé. Une organisation existante (par exemple
 *       créée sur le portail) dispense des étapes téléphone et profil.</li>
 * </ul>
 */
public final class OnboardingStepResolver {

    private OnboardingStepResolver() {
    }

    /**
     * @param phoneVerified          téléphone vérifié
     * @param businessActor          profil business actor existant (tenant système)
     * @param mfaEnabled             double authentification activée
     * @param hasOrganization        organisation Kernel liée au propriétaire
     * @param organizationGovernance {@code governanceStatus} de l'organisation (peut être null)
     */
    public static OnboardingStep resolve(boolean phoneVerified, boolean businessActor, boolean mfaEnabled,
                                         boolean hasOrganization, String organizationGovernance) {
        if (!hasOrganization) {
            if (!phoneVerified) {
                return OnboardingStep.PHONE;
            }
            if (!businessActor) {
                return OnboardingStep.BUSINESS_PROFILE;
            }
            return OnboardingStep.ORGANIZATION;
        }
        // Organisation déjà créée mais profil professionnel incomplet (NIU, RCCM, adresse) : Yowyob
        // bloquerait le compte à l'échéance, on fait compléter le profil d'abord.
        if (!businessActor) {
            return OnboardingStep.BUSINESS_PROFILE;
        }
        if (!mfaEnabled) {
            return OnboardingStep.MFA;
        }
        if (OrganizationCreationResult.fromGovernance(organizationGovernance) != OrganizationCreationResult.CREATED) {
            return OnboardingStep.PENDING_APPROVAL;
        }
        return OnboardingStep.DONE;
    }
}
