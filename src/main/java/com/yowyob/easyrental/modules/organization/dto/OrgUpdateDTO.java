package com.yowyob.easyrental.modules.organization.dto;

import com.fasterxml.jackson.annotation.JsonAlias;

/**
 * DTO pour la mise à jour des informations de l'organisation (onboarding et « Paramètres de
 * l'organisation »).
 *
 * <p>Mise à jour partielle : un champ absent ({@code null}) n'est pas modifié. Les règles (email bien
 * formé, téléphone mobile ou fixe camerounais normalisé en E.164, RCCM, NIU, longueurs des colonnes)
 * sont appliquées par {@code OrganizationRequestValidator} et {@code PhoneNumbers} dans le cas
 * d'usage, avec un message 400 en français. Il n'y a volontairement plus d'annotations
 * {@code @NotNull} : elles auraient rejeté toute mise à jour partielle si {@code @Valid} était activé.</p>
 *
 * <p>JSON en snake_case (configuration Jackson globale). Les clés camelCase des champs composés
 * ({@code postalCode}, {@code logoUrl}…) sont acceptées en alias : l'ancien assistant d'onboarding
 * les envoyait telles quelles et elles étaient ignorées sans erreur.</p>
 */
public record OrgUpdateDTO(
    String name,
    String description,
    String address,
    String city,
    @JsonAlias("postalCode")
    String postalCode,
    String region,
    String phone,
    String email,
    String website,
    String timezone,
    @JsonAlias("logoUrl")
    String logoUrl,
    @JsonAlias("registrationNumber")
    String registrationNumber,
    @JsonAlias("taxNumber")
    String taxNumber,
    @JsonAlias("isDriverBookingRequired")
    Boolean isDriverBookingRequired
) {}
