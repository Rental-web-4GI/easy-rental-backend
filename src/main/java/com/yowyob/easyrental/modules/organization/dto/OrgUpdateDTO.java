package com.yowyob.easyrental.modules.organization.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * DTO pour la mise à jour des informations de l'organisation.
 * Validations spécifiques au Cameroun (OHADA) :
 *  - Téléphone : mobile ou fixe camerounais, saisie souple ; normalisé en E.164 ({@code +237…}) par
 *    {@link PhoneNumbers} dans le cas d'usage (le motif ne fait que filtrer les caractères)
 *  - RCCM      : ex. RC/DLA/2020/B/1234
 *  - NIU       : ex. M000123456789A (14 chars : M ou P, 12 chiffres, 1 lettre maj)
 *
 * <p>JSON en snake_case (configuration Jackson globale). Les clés camelCase des champs composés
 * ({@code postalCode}, {@code logoUrl}…) sont acceptées en alias : l'ancien assistant d'onboarding
 * les envoyait telles quelles et elles étaient ignorées sans erreur.</p>
 */
public record OrgUpdateDTO(
    @NotNull
    String name,
    @NotNull
    String description,
    @NotNull
    String address,
    @NotNull
    String city,
    @NotNull
    @JsonAlias("postalCode")
    String postalCode,
    @NotNull
    String region,
    @NotNull
    @Pattern(regexp = PhoneNumbers.LENIENT_PATTERN, message = PhoneNumbers.LENIENT_MESSAGE)
    String phone,
    @NotNull
    @Email
    String email,
    @NotNull
    String website,
    @NotNull
    String timezone,
    @NotNull
    @JsonAlias("logoUrl")
    String logoUrl,
    @NotNull
    @Pattern(
        regexp = "^RC/[A-Z]{2,3}/\\d{4}/[A-Z]/\\d+$",
        message = "Format RCCM invalide. Exemple attendu : RC/DLA/2020/B/1234"
    )
    @JsonAlias("registrationNumber")
    String registrationNumber,
    @NotNull
    @Pattern(
        regexp = "^[MP]\\d{12}[A-Z]$",
        message = "Format NIU invalide. Exemple attendu : M000123456789A (14 caractères)"
    )
    @JsonAlias("taxNumber")
    String taxNumber,
    @NotNull
    @JsonAlias("isDriverBookingRequired")
    Boolean isDriverBookingRequired
) {}
