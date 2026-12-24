package com.yowyob.easyrental.modules.agency.application;

import com.yowyob.easyrental.modules.agency.dto.AgencyRequestDTO;
import com.yowyob.easyrental.shared.exception.ValidationException;

import java.util.regex.Pattern;

/**
 * Règles serveur du formulaire agence (création et mise à jour partielle).
 *
 * <p>Validation faite ici plutôt qu'avec {@code @Valid} : le même DTO sert à la création et aux mises à
 * jour partielles (un champ {@code null} n'est pas modifié), et une {@link ValidationException} renvoie
 * un 400 avec un message français affiché tel quel par le formulaire. Le téléphone suit la règle unique
 * {@code PhoneNumbers} (appliquée par le cas d'usage). Longueurs : celles des colonnes {@code agencies}.</p>
 */
final class AgencyRequestValidator {

    /** Adresse email simple : un « @ », un point dans le domaine, pas d'espace. */
    static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_ADDRESS_LENGTH = 255;
    private static final int MAX_CITY_LENGTH = 100;
    private static final int MAX_EMAIL_LENGTH = 255;
    private static final int MAX_LOGO_LENGTH = 255;
    private static final double MAX_LATITUDE = 90;
    private static final double MAX_LONGITUDE = 180;
    private static final double MAX_DEPOSIT = 100;

    private AgencyRequestValidator() {
    }

    /**
     * Vérifie le formulaire.
     *
     * @param request données reçues
     * @param creation {@code true} à la création : nom et ville obligatoires ; en mise à jour, un champ
     *                 absent ({@code null}) n'est pas modifié, mais le nom ne peut pas être vidé
     * @throws ValidationException au premier champ invalide, avec un message pour l'utilisateur
     */
    static void validate(AgencyRequestDTO request, boolean creation) {
        if (request == null) {
            throw new ValidationException("Formulaire agence vide.");
        }
        if (creation || request.name() != null) {
            requireText(request.name(), "Saisissez le nom de l'agence.");
        }
        maxLength(request.name(), MAX_NAME_LENGTH, "Le nom de l'agence");
        if (creation) {
            requireText(request.city(), "Saisissez la ville de l'agence.");
        }
        maxLength(request.city(), MAX_CITY_LENGTH, "La ville");
        maxLength(request.address(), MAX_ADDRESS_LENGTH, "L'adresse");
        maxLength(request.logoUrl(), MAX_LOGO_LENGTH, "L'adresse du logo");
        validateEmail(request.email());
        validateDeposit(request.depositPercentage());
        validateLocation(request);
    }

    private static void validateEmail(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String value = email.trim();
        if (value.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(value).matches()) {
            throw new ValidationException("Email de l'agence invalide (ex. agence@entreprise.cm). "
                    + "Laissez le champ vide pour utiliser celui de l'organisation.");
        }
    }

    private static void validateDeposit(Double deposit) {
        if (deposit == null) {
            return;
        }
        if (deposit.isNaN() || deposit < 0 || deposit > MAX_DEPOSIT) {
            throw new ValidationException("La caution doit être comprise entre 0 et 100 % du montant de la location.");
        }
    }

    private static void validateLocation(AgencyRequestDTO request) {
        if (request.clearsLocation()) {
            return;
        }
        Double latitude = request.latitude();
        Double longitude = request.longitude();
        if (latitude == null && longitude == null) {
            return;
        }
        if (latitude == null || longitude == null) {
            throw new ValidationException("Position de l'agence incomplète : latitude et longitude sont attendues "
                    + "ensemble.");
        }
        if (latitude.isNaN() || Math.abs(latitude) > MAX_LATITUDE
                || longitude.isNaN() || Math.abs(longitude) > MAX_LONGITUDE) {
            throw new ValidationException("Position de l'agence invalide : latitude entre -90 et 90, "
                    + "longitude entre -180 et 180.");
        }
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(message);
        }
    }

    private static void maxLength(String value, int max, String label) {
        if (value != null && value.trim().length() > max) {
            throw new ValidationException(label + " ne doit pas dépasser " + max + " caractères.");
        }
    }
}
