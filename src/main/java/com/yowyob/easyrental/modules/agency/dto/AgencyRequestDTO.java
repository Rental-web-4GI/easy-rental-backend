package com.yowyob.easyrental.modules.agency.dto;

import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import jakarta.validation.constraints.Pattern;

import java.util.UUID;

/**
 * DTO de création/mise à jour d'agence.
 * Téléphone : mobile ou fixe camerounais, saisie souple ; normalisé en E.164 ({@code +237…}) par
 * {@link PhoneNumbers} dans le cas d'usage (le motif ci-dessous ne fait que filtrer les caractères).
 */
public record AgencyRequestDTO(
    String name,
    String description,
    String address,
    String city,
    String country,
    String postalCode,
    String region,
    @Pattern(regexp = PhoneNumbers.LENIENT_PATTERN, message = PhoneNumbers.LENIENT_MESSAGE)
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
    String secondaryColor
) {

    /** Copie avec un autre téléphone (numéro normalisé par le cas d'usage). */
    public AgencyRequestDTO withPhone(String newPhone) {
        return new AgencyRequestDTO(name, description, address, city, country, postalCode, region, newPhone,
                email, managerId, latitude, longitude, geofenceRadius, is24Hours, timezone, workingHours,
                allowOnlineBooking, depositPercentage, logoUrl, primaryColor, secondaryColor);
    }
}