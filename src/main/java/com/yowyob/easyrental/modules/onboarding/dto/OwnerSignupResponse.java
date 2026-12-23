package com.yowyob.easyrental.modules.onboarding.dto;

/**
 * Réponse 201 de l'inscription : identifiant Yowyob retenu par le Kernel, adresse Yowyob et
 * statut ({@code EMAIL_VERIFICATION_REQUIRED}).
 */
public record OwnerSignupResponse(String username, String yowyobEmail, String status) {
}
