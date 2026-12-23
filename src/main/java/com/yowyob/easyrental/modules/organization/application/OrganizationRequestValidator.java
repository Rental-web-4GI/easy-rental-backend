package com.yowyob.easyrental.modules.organization.application;

import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.dto.OrgUpdateDTO;
import com.yowyob.easyrental.shared.exception.ValidationException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Règles serveur du profil d'organisation (onboarding et « Paramètres de l'organisation »).
 *
 * <p>Validation faite ici plutôt qu'avec {@code @Valid} : les mises à jour sont partielles (un champ
 * {@code null} n'est pas modifié) et une {@link ValidationException} renvoie un 400 avec un message
 * français affiché tel quel. Le téléphone suit la règle unique {@code PhoneNumbers} (appliquée par le cas
 * d'usage). RCCM et NIU ne sont revérifiés que s'ils changent : une ancienne valeur enregistrée dans un
 * autre format ne bloque pas la modification des autres champs. Longueurs : celles des colonnes
 * {@code organizations}.</p>
 */
final class OrganizationRequestValidator {

    /** Adresse email simple : un « @ », un point dans le domaine, pas d'espace. */
    static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    /** RCCM ou n° de déclaration d'entreprenant : formats variés, on ne filtre que les caractères. */
    static final Pattern RCCM = Pattern.compile("^[A-Za-z0-9/ .\\-]+$");
    /** NIU (DGI) : une lettre, 12 chiffres, une lettre (ex. M012345678901A). */
    static final Pattern NIU = Pattern.compile("^[A-Z]\\d{12}[A-Z]$");

    static final String ERR_EMAIL = "Email de l'organisation invalide (ex. contact@entreprise.cm).";
    static final String ERR_WEBSITE = "Site web invalide : saisissez une adresse sans espace "
            + "(ex. www.entreprise.cm).";
    static final String ERR_RCCM = "RCCM ou n° de déclaration invalide : lettres, chiffres, « / », « - », "
            + "points et espaces seulement (ex. RC/DLA/2020/B/1234).";
    static final String ERR_NIU = "NIU invalide : 14 caractères, une lettre, 12 chiffres puis une lettre "
            + "(ex. M012345678901A).";

    private static final int MAX_NAME_LENGTH = 255;
    private static final int MAX_ADDRESS_LENGTH = 255;
    private static final int MAX_CITY_LENGTH = 100;
    private static final int MAX_REGION_LENGTH = 100;
    private static final int MAX_POSTAL_CODE_LENGTH = 20;
    private static final int MAX_EMAIL_LENGTH = 255;
    private static final int MAX_WEBSITE_LENGTH = 255;
    private static final int MAX_TIMEZONE_LENGTH = 50;
    private static final int MAX_LOGO_LENGTH = 500;
    private static final int MAX_RCCM_LENGTH = 100;

    private OrganizationRequestValidator() {
    }

    /**
     * Vérifie le formulaire.
     *
     * @param request données reçues
     * @param current organisation enregistrée ({@code null} à la création)
     * @throws ValidationException au premier champ invalide, avec un message pour l'utilisateur
     */
    static void validate(OrgUpdateDTO request, OrganizationEntity current) {
        if (request == null) {
            throw new ValidationException("Formulaire organisation vide.");
        }
        maxLength(request.name(), MAX_NAME_LENGTH, "Le nom de l'organisation");
        maxLength(request.address(), MAX_ADDRESS_LENGTH, "L'adresse");
        maxLength(request.city(), MAX_CITY_LENGTH, "La ville");
        maxLength(request.region(), MAX_REGION_LENGTH, "La région");
        maxLength(request.postalCode(), MAX_POSTAL_CODE_LENGTH, "Le code postal");
        maxLength(request.timezone(), MAX_TIMEZONE_LENGTH, "Le fuseau horaire");
        maxLength(request.logoUrl(), MAX_LOGO_LENGTH, "L'adresse du logo");

        if (hasText(request.email())) {
            String email = request.email().trim();
            if (email.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(email).matches()) {
                throw new ValidationException(ERR_EMAIL);
            }
        }
        if (hasText(request.website())) {
            String website = request.website().trim();
            if (website.length() > MAX_WEBSITE_LENGTH || website.chars().anyMatch(Character::isWhitespace)) {
                throw new ValidationException(ERR_WEBSITE);
            }
        }
        String currentRccm = current == null ? null : current.getRegistrationNumber();
        if (hasText(request.registrationNumber()) && changed(request.registrationNumber(), currentRccm)) {
            String rccm = request.registrationNumber().trim();
            if (rccm.length() > MAX_RCCM_LENGTH || !RCCM.matcher(rccm).matches()) {
                throw new ValidationException(ERR_RCCM);
            }
        }
        String currentNiu = current == null ? null : current.getTaxNumber();
        if (hasText(request.taxNumber()) && changed(request.taxNumber(), currentNiu)
                && !NIU.matcher(compactUpper(request.taxNumber())).matches()) {
            throw new ValidationException(ERR_NIU);
        }
    }

    /**
     * NIU à enregistrer : la valeur actuelle si la saisie est identique (ancien format toléré), sinon la
     * saisie en majuscules sans espaces (déjà validée par {@link #validate}).
     */
    static String normalizeTaxNumber(String raw, String current) {
        return changed(raw, current) ? compactUpper(raw) : current;
    }

    private static boolean changed(String raw, String current) {
        return current == null || !compactUpper(raw).equals(compactUpper(current));
    }

    private static String compactUpper(String value) {
        return value == null ? "" : value.replaceAll("\\s", "").toUpperCase(Locale.ROOT);
    }

    private static void maxLength(String value, int max, String label) {
        if (value != null && value.trim().length() > max) {
            throw new ValidationException(label + " ne doit pas dépasser " + max + " caractères.");
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
