package com.yowyob.easyrental.modules.rental.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.yowyob.easyrental.shared.enums.PaymentMethod;
import com.yowyob.easyrental.shared.enums.RentalType;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Location ou réservation saisie au comptoir de l'agence.
 *
 * <p>Obligatoires : nom, téléphone et n° de pièce d'identité (CNI ou passeport) du client, véhicule, dates,
 * type. Facultatifs : email du client (emails de caution), chauffeur (selon le réglage de l'organisation),
 * date d'expiration du permis du client quand il conduit lui-même (contrôlée si renseignée).</p>
 */
public record AgencyRentalRequest(
    @NotNull @JsonAlias("client_name") String clientName,
    @NotNull @JsonAlias("client_phone") String clientPhone,
    @JsonAlias("client_email") String clientEmail,
    @JsonAlias("cni_number") String cniNumber,
    @NotNull @JsonAlias("vehicle_id") UUID vehicleId,
    @JsonAlias("driver_id") UUID driverId,
    @NotNull @JsonAlias("start_date") LocalDateTime startDate,
    @NotNull @JsonAlias("end_date") LocalDateTime endDate,
    @NotNull @JsonAlias("rental_type") RentalType rentalType,
    /** Walk-in counter payment (defaults to 60 % deposit when null). */
    @JsonAlias("initial_payment_amount") BigDecimal initialPaymentAmount,
    @JsonAlias("payment_method") PaymentMethod paymentMethod,
    /** Expiration du permis du client, s'il conduit lui-même (facultatif). */
    @JsonAlias("client_license_expiry") LocalDate clientLicenseExpiry
) {

    /** Copie avec les champs client nettoyés (téléphone E.164, email et pièce normalisés par le cas d'usage). */
    public AgencyRentalRequest withClientContact(String phone, String email, String cni) {
        return new AgencyRentalRequest(clientName, phone, email, cni, vehicleId, driverId, startDate,
                endDate, rentalType, initialPaymentAmount, paymentMethod, clientLicenseExpiry);
    }
}
