package com.yowyob.easyrental.modules.agency.dto;

import com.yowyob.easyrental.shared.utils.PhoneNumbers;

import java.util.UUID;

/**
 * DTO de création/mise à jour d'agence (JSON snake_case).
 *
 * <p>Les règles (nom et ville requis à la création, téléphone, email, caution, coordonnées…) sont
 * appliquées par {@code AgencyRequestValidator} dans le cas d'usage, avec un message 400 en français :
 * le même DTO sert à la création et aux mises à jour partielles (un champ {@code null} n'est pas
 * modifié), ce que des annotations {@code @Valid} ne savent pas distinguer.</p>
 *
 * <p>Téléphone : mobile ou fixe camerounais, saisie souple ; normalisé en E.164 ({@code +237…}) par
 * {@link PhoneNumbers}. À la création, vide → téléphone de l'organisation (ou mobile vérifié du
 * propriétaire).</p>
 *
 * <p>{@code clearLocation} : {@code true} efface la position (latitude et longitude). Sans lui, des
 * coordonnées {@code null} veulent dire « non modifiées » (mise à jour partielle).</p>
 */
public record AgencyRequestDTO(
    String name,
    String description,
    String address,
    String city,
    String country,
    String postalCode,
    String region,
    String phone,
    String email,
    UUID managerId,
    Double latitude,
    Double longitude,
    Double geofenceRadius,
    Boolean is24Hours,
    String timezone,
    String workingHours,
    Boolean allowOnlineBooking,
    Double depositPercentage,
    String logoUrl,
    String primaryColor,
    String secondaryColor,
    Boolean clearLocation
) {

    /** Copie avec un autre téléphone (numéro normalisé par le cas d'usage). */
    public AgencyRequestDTO withPhone(String newPhone) {
        return new AgencyRequestDTO(name, description, address, city, country, postalCode, region, newPhone,
                email, managerId, latitude, longitude, geofenceRadius, is24Hours, timezone, workingHours,
                allowOnlineBooking, depositPercentage, logoUrl, primaryColor, secondaryColor, clearLocation);
    }

    /** {@code true} si la requête demande explicitement d'effacer la position. */
    public boolean clearsLocation() {
        return Boolean.TRUE.equals(clearLocation);
    }
}
