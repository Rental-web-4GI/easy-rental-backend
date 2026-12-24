package com.yowyob.easyrental.modules.rental.application;

import com.yowyob.easyrental.shared.exception.ValidationException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Validité du permis de conduire du conducteur d'une location (chauffeur assigné, ou client qui conduit
 * lui-même et dont la date d'expiration du permis a été saisie au comptoir).
 *
 * <p>Le permis doit être valide pendant toute la location : refus (400) s'il est déjà expiré au départ,
 * ou s'il expire avant la date de retour. Une date d'expiration absente n'est pas contrôlée (fiches
 * anciennes ; le permis reste vérifié physiquement avant la remise des clés).</p>
 */
public final class DrivingLicenseRules {

    private static final DateTimeFormatter FR_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private DrivingLicenseRules() {
    }

    /**
     * @param expiry     date d'expiration du permis (null → pas de contrôle)
     * @param start      départ de la location
     * @param end        retour prévu
     * @param driverDesc conducteur concerné dans le message, ex. « du chauffeur Jean Dupont » ou « du client »
     * @param remedy     action proposée, ex. « Choisissez un autre chauffeur. »
     * @throws ValidationException si le permis est expiré au départ ou expire avant le retour
     */
    public static void requireValidDuring(LocalDate expiry, LocalDateTime start, LocalDateTime end,
                                          String driverDesc, String remedy) {
        if (expiry == null || start == null) {
            return;
        }
        LocalDate startDay = start.toLocalDate();
        LocalDate endDay = end != null ? end.toLocalDate() : startDay;
        String suffix = remedy == null || remedy.isBlank() ? "" : " " + remedy;
        if (expiry.isBefore(startDay)) {
            throw new ValidationException("Le permis de conduire " + driverDesc + " a expiré le "
                    + expiry.format(FR_DATE) + " : la location ne peut pas être enregistrée." + suffix);
        }
        if (expiry.isBefore(endDay)) {
            throw new ValidationException("Le permis de conduire " + driverDesc + " expire le "
                    + expiry.format(FR_DATE) + ", avant la fin de la location (" + endDay.format(FR_DATE)
                    + ")." + suffix);
        }
    }

    /** Libellé « du chauffeur Prénom Nom » (ou « du chauffeur » si le nom est inconnu). */
    public static String driverDescription(String firstname, String lastname) {
        String name = ((firstname == null ? "" : firstname.trim()) + " "
                + (lastname == null ? "" : lastname.trim())).trim();
        return name.isEmpty() ? "du chauffeur" : "du chauffeur " + name;
    }
}
