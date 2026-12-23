package com.yowyob.easyrental.shared.utils;

import com.yowyob.easyrental.shared.exception.ValidationException;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Numéros de téléphone : règle unique de l'application (identique à {@code phone.ts} côté frontend).
 *
 * <ul>
 *   <li><b>Saisie souple</b> : espaces, points, tirets et parenthèses ignorés. Préfixes camerounais
 *       acceptés : {@code +237}, {@code 00237}, {@code 237} (suivi de 9 chiffres) ou rien (9 chiffres).</li>
 *   <li><b>Types</b> : mobile camerounais (9 chiffres, commence par 6), fixe camerounais (9 chiffres,
 *       commence par 2), international ({@code +} ou {@code 00} puis 8 à 15 chiffres, indicatif ≠ 237).</li>
 *   <li><b>Stockage</b> : toujours en E.164 ({@code +237678123456}, {@code +33612345678}).</li>
 * </ul>
 *
 * <p>Les anciennes valeurs en base ({@code 678123456}) ne sont pas migrées : elles ne sont revalidées
 * que lorsqu'elles sont modifiées (voir {@link #normalizeUpdate}).</p>
 */
public final class PhoneNumbers {

    /** Ce qu'un champ accepte. */
    public enum Kind {
        /** Mobile camerounais uniquement (SMS, paiement mobile money). */
        MOBILE_CM,
        /** Mobile ou fixe camerounais (agence, organisation). */
        CM,
        /** Mobile/fixe camerounais ou numéro international (client, chauffeur, contacts). */
        ANY
    }

    /**
     * Motif permissif pour un éventuel {@code @Pattern} de DTO : seulement les caractères d'un numéro.
     * La vraie règle est appliquée dans les cas d'usage (les DTO ne sont pas validés par {@code @Valid}).
     */
    public static final String LENIENT_PATTERN = "^[+0-9 ().\\-]*$";

    /** Message associé à {@link #LENIENT_PATTERN}. */
    public static final String LENIENT_MESSAGE =
            "Numéro de téléphone invalide. Ex. 6 78 12 34 56 ou +237 6 78 12 34 56";

    public static final String CM_COUNTRY_CODE = "237";

    public static final String ERR_REQUIRED = "Saisissez un numéro de téléphone.";
    public static final String ERR_CHARACTERS = "Seuls les chiffres et le + initial sont acceptés.";
    public static final String ERR_TOO_SHORT = "Numéro trop court : 9 chiffres attendus (ex. 6 78 12 34 56).";
    public static final String ERR_TOO_LONG = "Numéro trop long : 9 chiffres attendus. "
            + "Pour un numéro étranger, commencez par + et l’indicatif.";
    public static final String ERR_CM_LENGTH = "Après l’indicatif +237, saisissez 9 chiffres.";
    public static final String ERR_CM_PREFIX = "Un numéro camerounais commence par 6 (mobile) ou 2 (fixe).";
    public static final String ERR_MOBILE_PREFIX = "Un mobile commence par 6.";
    public static final String ERR_MOBILE_ONLY =
            "Un mobile commence par 6 : les numéros fixes ne sont pas acceptés ici.";
    public static final String ERR_CM_ONLY = "Seuls les numéros camerounais (+237) sont acceptés ici.";
    public static final String ERR_INTL_LENGTH =
            "Numéro international invalide : l’indicatif et le numéro font 8 à 15 chiffres.";
    public static final String ERR_INTL_COUNTRY = "Indicatif pays invalide.";

    private static final Pattern SEPARATORS = Pattern.compile("[\\s.\\-()\\u00A0]");
    private static final Pattern ALLOWED = Pattern.compile("^\\+?\\d+$");
    private static final int CM_NATIONAL_LENGTH = 9;
    private static final int INTL_MIN_DIGITS = 8;
    private static final int INTL_MAX_DIGITS = 15;

    private PhoneNumbers() {
    }

    /** Résultat d'analyse : soit un numéro E.164, soit un message d'erreur. */
    private record Parsed(String e164, String error) {
        static Parsed ok(String e164) {
            return new Parsed(e164, null);
        }

        static Parsed fail(String error) {
            return new Parsed(null, error);
        }
    }

    /** Numéro au format E.164, ou vide si la saisie est vide ou invalide pour ce champ. */
    public static Optional<String> normalize(String raw, Kind kind) {
        return Optional.ofNullable(parse(raw, kind).e164());
    }

    /** Message d'erreur précis (en français), ou vide si le numéro est valide. Saisie vide → erreur. */
    public static Optional<String> validate(String raw, Kind kind) {
        return Optional.ofNullable(parse(raw, kind).error());
    }

    /** {@code true} si la saisie est vide (séparateurs compris). */
    public static boolean isBlank(String raw) {
        return compact(raw).isEmpty();
    }

    /**
     * Champ obligatoire : renvoie le numéro E.164.
     *
     * @param label libellé du champ dans le message d'erreur (ex. « Téléphone de l'agence »)
     * @throws ValidationException (400) si la saisie est vide ou invalide
     */
    public static String require(String raw, Kind kind, String label) {
        Parsed parsed = parse(raw, kind);
        if (parsed.error() != null) {
            throw new ValidationException(label + " : " + parsed.error());
        }
        return parsed.e164();
    }

    /**
     * Champ facultatif : vide → {@code null}, sinon numéro E.164.
     *
     * @throws ValidationException (400) si la saisie est renseignée mais invalide
     */
    public static String normalizeOptional(String raw, Kind kind, String label) {
        return isBlank(raw) ? null : require(raw, kind, label);
    }

    /**
     * Mise à jour d'une fiche : vide → {@code null} (le champ n'est pas modifié) ; numéro valide → E.164 ;
     * numéro invalide mais identique à la valeur enregistrée (ancien format) → valeur enregistrée, pour ne
     * pas empêcher la modification des autres champs.
     *
     * @throws ValidationException (400) si le numéro a été modifié et qu'il est invalide
     */
    public static String normalizeUpdate(String raw, String current, Kind kind, String label) {
        if (isBlank(raw)) {
            return null;
        }
        Parsed parsed = parse(raw, kind);
        if (parsed.error() == null) {
            return parsed.e164();
        }
        if (current != null && compact(raw).equals(compact(current))) {
            return current;
        }
        throw new ValidationException(label + " : " + parsed.error());
    }

    /**
     * Valeur tolérante, pour les payloads Kernel et les données reçues du Kernel : E.164 si le numéro est
     * lisible (tous types), sinon la valeur d'origine sans espaces superflus ; vide → {@code null}.
     */
    public static String toE164OrRaw(String value) {
        if (isBlank(value)) {
            return null;
        }
        return normalize(value, Kind.ANY).orElse(value.trim());
    }

    /** Numéro masqué pour les journaux ({@code +2376******45}) : ne jamais journaliser un numéro complet. */
    public static String mask(String phone) {
        String p = phone == null ? "" : compact(phone);
        if (p.length() < 7) {
            return "***";
        }
        return p.substring(0, 5) + "*".repeat(p.length() - 7) + p.substring(p.length() - 2);
    }

    private static String compact(String raw) {
        return raw == null ? "" : SEPARATORS.matcher(raw).replaceAll("");
    }

    private static Parsed parse(String raw, Kind kind) {
        String value = compact(raw);
        if (value.isEmpty()) {
            return Parsed.fail(ERR_REQUIRED);
        }
        if (!ALLOWED.matcher(value).matches()) {
            return Parsed.fail(ERR_CHARACTERS);
        }
        String national;
        if (value.startsWith("+") || value.startsWith("00")) {
            String digits = value.startsWith("+") ? value.substring(1) : value.substring(2);
            if (digits.startsWith(CM_COUNTRY_CODE)) {
                national = digits.substring(CM_COUNTRY_CODE.length());
                if (national.length() != CM_NATIONAL_LENGTH) {
                    return Parsed.fail(ERR_CM_LENGTH);
                }
            } else {
                return parseInternational(digits, kind);
            }
        } else if (value.length() == CM_NATIONAL_LENGTH) {
            national = value;
        } else if (value.length() == CM_COUNTRY_CODE.length() + CM_NATIONAL_LENGTH
                && value.startsWith(CM_COUNTRY_CODE)) {
            national = value.substring(CM_COUNTRY_CODE.length());
        } else if (value.length() < CM_NATIONAL_LENGTH) {
            return Parsed.fail(ERR_TOO_SHORT);
        } else if (value.startsWith(CM_COUNTRY_CODE)
                && value.length() < CM_COUNTRY_CODE.length() + CM_NATIONAL_LENGTH) {
            return Parsed.fail(ERR_CM_LENGTH);
        } else {
            return Parsed.fail(ERR_TOO_LONG);
        }
        return checkCameroonPrefix(national, kind);
    }

    private static Parsed parseInternational(String digits, Kind kind) {
        if (kind != Kind.ANY) {
            return Parsed.fail(ERR_CM_ONLY);
        }
        if (digits.isEmpty() || digits.charAt(0) == '0') {
            return Parsed.fail(ERR_INTL_COUNTRY);
        }
        if (digits.length() < INTL_MIN_DIGITS || digits.length() > INTL_MAX_DIGITS) {
            return Parsed.fail(ERR_INTL_LENGTH);
        }
        return Parsed.ok("+" + digits);
    }

    private static Parsed checkCameroonPrefix(String national, Kind kind) {
        char first = national.charAt(0);
        if (kind == Kind.MOBILE_CM) {
            if (first == '2') {
                return Parsed.fail(ERR_MOBILE_ONLY);
            }
            if (first != '6') {
                return Parsed.fail(ERR_MOBILE_PREFIX);
            }
        } else if (first != '6' && first != '2') {
            return Parsed.fail(ERR_CM_PREFIX);
        }
        return Parsed.ok("+" + CM_COUNTRY_CODE + national);
    }
}
