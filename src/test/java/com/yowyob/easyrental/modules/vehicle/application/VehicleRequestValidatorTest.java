package com.yowyob.easyrental.modules.vehicle.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yowyob.easyrental.modules.vehicle.dto.VehicleRequestDTO;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Règles serveur du formulaire véhicule allégé (P2-3 / P2-4).
 */
class VehicleRequestValidatorTest {

    private static VehicleRequestDTO request(String plate, LocalDateTime year, Integer places,
            BigDecimal perDay, BigDecimal perHour) {
        return new VehicleRequestDTO(
                UUID.randomUUID(), UUID.randomUUID(), plate, null, "Toyota", "Yaris",
                year, places, 0.0, null, null, "MANUAL", null, null, null, null, null, null, perDay, perHour);
    }

    @Test
    void minimalCreationWithDailyPriceOnlyIsAccepted() {
        assertThatCode(() -> VehicleRequestValidator.validate(
                request("LT-456-CE", null, null, BigDecimal.valueOf(25_000), null), true))
                .doesNotThrowAnyException();
    }

    @Test
    void updateDoesNotRequirePrices() {
        assertThatCode(() -> VehicleRequestValidator.validate(request("LT-456-CE", null, 5, null, null), false))
                .doesNotThrowAnyException();
    }

    @Test
    void creationRequiresPositiveDailyPrice() {
        assertThatThrownBy(() -> VehicleRequestValidator.validate(request("LT-1", null, 5, null, null), true))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("prix par jour");
        assertThatThrownBy(() -> VehicleRequestValidator.validate(
                request("LT-1", null, 5, BigDecimal.ZERO, null), true))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VehicleRequestValidator.validate(
                request("LT-1", null, 5, BigDecimal.valueOf(6_000_000), null), true))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void hourlyPriceIsOptionalButMustBePositiveWhenGiven() {
        assertThatThrownBy(() -> VehicleRequestValidator.validate(
                request("LT-1", null, 5, BigDecimal.TEN, BigDecimal.ZERO), true))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("prix par heure");
    }

    @Test
    void rejectsMissingRequiredIdentity() {
        assertThatThrownBy(() -> VehicleRequestValidator.validate(request(" ", null, 5, null, null), false))
                .hasMessage("Indiquez l'immatriculation du véhicule.");
        VehicleRequestDTO noCategory = new VehicleRequestDTO(
                UUID.randomUUID(), null, "LT-1", null, "Toyota", "Yaris",
                null, 5, 0.0, null, null, null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> VehicleRequestValidator.validate(noCategory, false))
                .hasMessage("Sélectionnez la catégorie du véhicule.");
    }

    @Test
    void rejectsUnrealisticYearPlacesAndMileage() {
        assertThatThrownBy(() -> VehicleRequestValidator.validate(
                request("LT-1", LocalDateTime.of(1900, 1, 1, 0, 0), 5, null, null), false))
                .hasMessageContaining("année de production");
        assertThatThrownBy(() -> VehicleRequestValidator.validate(
                request("LT-1", LocalDateTime.of(Year.now().getValue() + 2, 1, 1, 0, 0), 5, null, null), false))
                .hasMessageContaining("année de production");
        assertThatThrownBy(() -> VehicleRequestValidator.validate(request("LT-1", null, 0, null, null), false))
                .hasMessageContaining("places");
        VehicleRequestDTO negativeMileage = new VehicleRequestDTO(
                UUID.randomUUID(), UUID.randomUUID(), "LT-1", null, "Toyota", "Yaris",
                null, 5, -1.0, null, null, null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> VehicleRequestValidator.validate(negativeMileage, false))
                .hasMessageContaining("kilométrage");
    }

    @Test
    void acceptsUpToEightPhotosAndRejectsMore() {
        String[] eight = new String[VehicleRequestValidator.MAX_IMAGES];
        java.util.Arrays.fill(eight, "/uploads/photo.jpg");
        VehicleRequestDTO withEight = new VehicleRequestDTO(
                UUID.randomUUID(), UUID.randomUUID(), "LT-1", null, "Toyota", "Yaris",
                null, 5, 0.0, null, null, null, null, null, null, null, null, eight, null, null);
        assertThatCode(() -> VehicleRequestValidator.validate(withEight, false)).doesNotThrowAnyException();

        String[] nine = java.util.Arrays.copyOf(eight, VehicleRequestValidator.MAX_IMAGES + 1);
        nine[VehicleRequestValidator.MAX_IMAGES] = "/uploads/photo9.jpg";
        VehicleRequestDTO withNine = new VehicleRequestDTO(
                UUID.randomUUID(), UUID.randomUUID(), "LT-1", null, "Toyota", "Yaris",
                null, 5, 0.0, null, null, null, null, null, null, null, null, nine, null, null);
        assertThatThrownBy(() -> VehicleRequestValidator.validate(withNine, false))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("8 photos");
    }
}
