package com.yowyob.easyrental.modules.rental.application;

import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrivingLicenseRulesTest {

    private static final LocalDateTime START = LocalDateTime.of(2027, 3, 10, 9, 0);
    private static final LocalDateTime END = LocalDateTime.of(2027, 3, 15, 18, 0);

    @Test
    void expiredBeforeStartShouldBeRejected() {
        ValidationException e = assertThrows(ValidationException.class, () -> DrivingLicenseRules
                .requireValidDuring(LocalDate.of(2027, 3, 9), START, END, "du client", "Autre action."));
        assertEquals("Le permis de conduire du client a expiré le 09/03/2027 : la location ne peut pas être "
                + "enregistrée. Autre action.", e.getMessage());
    }

    @Test
    void expiringDuringRentalShouldBeRejected() {
        ValidationException e = assertThrows(ValidationException.class, () -> DrivingLicenseRules
                .requireValidDuring(LocalDate.of(2027, 3, 12), START, END, "du chauffeur Jean", null));
        assertTrue(e.getMessage().contains("expire le 12/03/2027, avant la fin de la location (15/03/2027)"));
    }

    @Test
    void validUntilReturnDayShouldBeAccepted() {
        assertDoesNotThrow(() -> DrivingLicenseRules
                .requireValidDuring(LocalDate.of(2027, 3, 15), START, END, "du client", null));
    }

    @Test
    void missingExpiryShouldNotBeChecked() {
        assertDoesNotThrow(() -> DrivingLicenseRules.requireValidDuring(null, START, END, "du client", null));
    }

    @Test
    void driverDescriptionShouldFallBackWhenNameIsMissing() {
        assertEquals("du chauffeur", DrivingLicenseRules.driverDescription(null, " "));
        assertEquals("du chauffeur Jean Mbarga", DrivingLicenseRules.driverDescription("Jean", "Mbarga"));
    }
}
