package com.yowyob.easyrental.modules.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Mise à jour du profil de l'utilisateur connecté.
 *
 * @param phone facultatif ; {@code null} = inchangé, vide = effacé. Modifiable ici par les clients
 *              uniquement (le mobile des propriétaires est vérifié par SMS à l'inscription).
 */
public record UserProfileUpdateDTO(
    @NotBlank(message = "Le prénom est requis") String firstname,
    @NotBlank(message = "Le nom est requis") String lastname,
    String phone
) {}
