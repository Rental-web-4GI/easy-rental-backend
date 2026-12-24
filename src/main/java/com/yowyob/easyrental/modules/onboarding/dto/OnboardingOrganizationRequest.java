package com.yowyob.easyrental.modules.onboarding.dto;

/**
 * Création de l'organisation : {@code { "name" }}.
 *
 * @param city     ville du siège (ajout au contrat, facultatif côté serveur) : recopiée dans la fiche de
 *                 l'organisation et dans le siège créé par le Kernel
 * @param password ajout au contrat, facultatif : mot de passe Yowyob, exigé (HTTP 428) seulement si
 *                 Rental doit entrer dans l'espace du propriétaire et n'a pas encore de jeton d'espace
 *                 (le Kernel n'ouvre un espace qu'avec discover-contexts, donc le mot de passe)
 */
public record OnboardingOrganizationRequest(String name, String password, String city) {

    public OnboardingOrganizationRequest(String name, String password) {
        this(name, password, null);
    }

    /** Jamais de mot de passe dans les journaux. */
    @Override
    public String toString() {
        return "OnboardingOrganizationRequest[name=" + name + ", city=" + city + "]";
    }
}
