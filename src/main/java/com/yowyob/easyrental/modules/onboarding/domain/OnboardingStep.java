package com.yowyob.easyrental.modules.onboarding.domain;

/**
 * Étape suivante de l'inscription d'un propriétaire.
 * Ordre : Téléphone → Profil professionnel → Organisation → Double authentification.
 */
public enum OnboardingStep {
    PHONE,
    BUSINESS_PROFILE,
    ORGANIZATION,
    MFA,
    PENDING_APPROVAL,
    DONE
}
