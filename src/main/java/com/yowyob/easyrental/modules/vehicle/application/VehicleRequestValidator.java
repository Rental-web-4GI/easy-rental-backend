package com.yowyob.easyrental.modules.vehicle.application;

import com.yowyob.easyrental.modules.vehicle.dto.VehicleRequestDTO;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.math.BigDecimal;
import java.time.Year;

/**
 * Règles serveur du formulaire véhicule (création et modification).
 *
 * <p>Validation faite ici plutôt qu'avec {@code @Valid} : les erreurs de liaison WebFlux ne sont pas traduites
 * par le gestionnaire global (message technique en anglais), alors qu'une {@link ValidationException} renvoie
 * un 400 avec un message français affiché tel quel par le formulaire. Les bornes de prix sont celles du
 * catalogue client ({@code catalog.filters.ts}) : un prix hors bornes y serait masqué.</p>
 */
final class VehicleRequestValidator {

    static final int MIN_PRODUCTION_YEAR = 1950;
    static final BigDecimal MAX_PRICE_PER_DAY = BigDecimal.valueOf(5_000_000);
    static final BigDecimal MAX_PRICE_PER_HOUR = BigDecimal.valueOf(500_000);
    private static final int MAX_PLACES = 99;
    /** Photos par véhicule : même limite que le formulaire (VehicleFormModal, MAX_VEHICLE_PHOTOS). */
    static final int MAX_IMAGES = 8;
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_PLATE_LENGTH = 50;
    private static final int MAX_COLOR_LENGTH = 50;

    private VehicleRequestValidator() {
    }

    /**
     * Vérifie le formulaire.
     *
     * @param request données reçues
     * @param creation {@code true} à la création : le prix par jour devient obligatoire
     * @throws ValidationException au premier champ invalide, avec un message pour l'utilisateur
     */
    static void validate(VehicleRequestDTO request, boolean creation) {
        if (request == null) {
            throw new ValidationException("Formulaire véhicule vide.");
        }
        if (request.agencyId() == null) {
            throw new ValidationException("Sélectionnez l'agence du véhicule.");
        }
        if (request.categoryId() == null) {
            throw new ValidationException("Sélectionnez la catégorie du véhicule.");
        }
        requireText(request.brand(), MAX_NAME_LENGTH, "la marque", "La marque");
        requireText(request.model(), MAX_NAME_LENGTH, "le modèle", "Le modèle");
        requireText(request.licencePlate(), MAX_PLATE_LENGTH, "l'immatriculation", "L'immatriculation");
        maxLength(request.vinNumber(), MAX_NAME_LENGTH, "Le VIN");
        maxLength(request.color(), MAX_COLOR_LENGTH, "La couleur");

        if (request.places() != null && (request.places() < 1 || request.places() > MAX_PLACES)) {
            throw new ValidationException("Le nombre de places doit être compris entre 1 et " + MAX_PLACES + ".");
        }
        if (request.kilometrage() != null && request.kilometrage() < 0) {
            throw new ValidationException("Le kilométrage ne peut pas être négatif.");
        }
        if (request.yearProduction() != null) {
            int year = request.yearProduction().getYear();
            int maxYear = Year.now().getValue() + 1;
            if (year < MIN_PRODUCTION_YEAR || year > maxYear) {
                throw new ValidationException("L'année de production doit être comprise entre "
                        + MIN_PRODUCTION_YEAR + " et " + maxYear + ".");
            }
        }
        if (request.images() != null && request.images().length > MAX_IMAGES) {
            throw new ValidationException("Un véhicule a au maximum " + MAX_IMAGES + " photos.");
        }
        if (creation) {
            validatePrices(request.pricePerDay(), request.pricePerHour());
        }
    }

    private static void validatePrices(BigDecimal perDay, BigDecimal perHour) {
        if (perDay == null) {
            throw new ValidationException(
                    "Indiquez le prix par jour. Sans prix, le véhicule n'apparaît pas au catalogue.");
        }
        if (perDay.signum() <= 0 || perDay.compareTo(MAX_PRICE_PER_DAY) > 0) {
            throw new ValidationException("Le prix par jour doit être supérieur à 0 et ne pas dépasser "
                    + "5 000 000 FCFA.");
        }
        if (perHour != null && (perHour.signum() <= 0 || perHour.compareTo(MAX_PRICE_PER_HOUR) > 0)) {
            throw new ValidationException("Le prix par heure (facultatif) doit être supérieur à 0 et ne pas "
                    + "dépasser 500 000 FCFA.");
        }
    }

    private static void requireText(String value, int maxLength, String missingLabel, String fieldLabel) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("Indiquez " + missingLabel + " du véhicule.");
        }
        maxLength(value, maxLength, fieldLabel);
    }

    private static void maxLength(String value, int maxLength, String fieldLabel) {
        if (value != null && value.trim().length() > maxLength) {
            throw new ValidationException(fieldLabel + " ne doit pas dépasser " + maxLength + " caractères.");
        }
    }
}
