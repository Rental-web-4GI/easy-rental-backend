package com.yowyob.easyrental.shared.utils;

import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.utils.PhoneNumbers.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Règle unique des numéros de téléphone (mêmes cas que {@code phone.ts} côté frontend). */
class PhoneNumbersTest {

    @ParameterizedTest(name = "[{1}] « {0} » → {2}")
    @CsvSource(delimiter = '|', value = {
        // Saisie souple, préfixes camerounais acceptés
        "678123456            | MOBILE_CM | +237678123456",
        "+237 678 12 34 56    | MOBILE_CM | +237678123456",
        "+237 6 78 12 34 56   | MOBILE_CM | +237678123456",
        "00237678123456       | MOBILE_CM | +237678123456",
        "237678123456         | MOBILE_CM | +237678123456",
        "6.78.12.34.56        | MOBILE_CM | +237678123456",
        "(+237) 6-78-12-34-56 | MOBILE_CM | +237678123456",
        // Fixe camerounais
        "222123456            | CM        | +237222123456",
        "+237 2 22 12 34 56   | CM        | +237222123456",
        "678123456            | CM        | +237678123456",
        // Tous types, international compris
        "222123456            | ANY       | +237222123456",
        "678123456            | ANY       | +237678123456",
        "+33612345678         | ANY       | +33612345678",
        "+33 6 12 34 56 78    | ANY       | +33612345678",
        "0033612345678        | ANY       | +33612345678",
        "+12025550123         | ANY       | +12025550123",
        "+22912345678         | ANY       | +22912345678",
    })
    void normaliseEnE164(String raw, Kind kind, String expected) {
        assertThat(PhoneNumbers.normalize(raw, kind)).contains(expected);
        assertThat(PhoneNumbers.validate(raw, kind)).isEmpty();
    }

    @ParameterizedTest(name = "[{1}] « {0} » refusé")
    @CsvSource(delimiter = '|', value = {
        "222123456         | MOBILE_CM | " + PhoneNumbers.ERR_MOBILE_ONLY,
        "512345678         | MOBILE_CM | " + PhoneNumbers.ERR_MOBILE_PREFIX,
        "512345678         | CM        | " + PhoneNumbers.ERR_CM_PREFIX,
        "712345678         | ANY       | " + PhoneNumbers.ERR_CM_PREFIX,
        "+33612345678      | MOBILE_CM | " + PhoneNumbers.ERR_CM_ONLY,
        "+33612345678      | CM        | " + PhoneNumbers.ERR_CM_ONLY,
        "67812345          | ANY       | " + PhoneNumbers.ERR_TOO_SHORT,
        "6781234567        | ANY       | " + PhoneNumbers.ERR_TOO_LONG,
        "23767812345       | ANY       | " + PhoneNumbers.ERR_CM_LENGTH,
        "+23767812345      | ANY       | " + PhoneNumbers.ERR_CM_LENGTH,
        "+2376781234567    | ANY       | " + PhoneNumbers.ERR_CM_LENGTH,
        "abc               | ANY       | " + PhoneNumbers.ERR_CHARACTERS,
        "6781234a6         | ANY       | " + PhoneNumbers.ERR_CHARACTERS,
        "+1234567          | ANY       | " + PhoneNumbers.ERR_INTL_LENGTH,
        "+1234567890123456 | ANY       | " + PhoneNumbers.ERR_INTL_LENGTH,
        "+0612345678       | ANY       | " + PhoneNumbers.ERR_INTL_COUNTRY,
        "+                 | ANY       | " + PhoneNumbers.ERR_CHARACTERS,
    })
    void refuseAvecUnMessagePrecis(String raw, Kind kind, String expectedError) {
        assertThat(PhoneNumbers.normalize(raw, kind)).isEmpty();
        assertThat(PhoneNumbers.validate(raw, kind)).contains(expectedError);
    }

    @Test
    void saisieVide() {
        assertThat(PhoneNumbers.validate(null, Kind.ANY)).contains(PhoneNumbers.ERR_REQUIRED);
        assertThat(PhoneNumbers.validate("  ", Kind.ANY)).contains(PhoneNumbers.ERR_REQUIRED);
        assertThat(PhoneNumbers.isBlank(" - ")).isTrue();
        assertThat(PhoneNumbers.normalizeOptional("", Kind.CM, "Téléphone")).isNull();
        assertThatThrownBy(() -> PhoneNumbers.require(null, Kind.ANY, "Téléphone du client"))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Téléphone du client : " + PhoneNumbers.ERR_REQUIRED);
    }

    @Test
    void requireEtNormalizeOptional() {
        assertThat(PhoneNumbers.require("6 78 12 34 56", Kind.MOBILE_CM, "Mobile")).isEqualTo("+237678123456");
        assertThat(PhoneNumbers.normalizeOptional("222123456", Kind.CM, "Téléphone")).isEqualTo("+237222123456");
        assertThatThrownBy(() -> PhoneNumbers.normalizeOptional("222123456", Kind.MOBILE_CM, "Mobile"))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Mobile : " + PhoneNumbers.ERR_MOBILE_ONLY);
    }

    @Test
    void miseAJour_ancienneValeurNonModifieeToleree() {
        // Valeur héritée illisible, renvoyée telle quelle (ou avec d'autres espaces) : conservée.
        assertThat(PhoneNumbers.normalizeUpdate("+237 6900000016", "+237 6900000016", Kind.ANY, "Tél"))
                .isEqualTo("+237 6900000016");
        assertThat(PhoneNumbers.normalizeUpdate("+2376900000016", "+237 6900000016", Kind.ANY, "Tél"))
                .isEqualTo("+237 6900000016");
        // Ancien format lisible : converti en E.164.
        assertThat(PhoneNumbers.normalizeUpdate("678123456", "678123456", Kind.CM, "Tél"))
                .isEqualTo("+237678123456");
        // Vide : champ non modifié.
        assertThat(PhoneNumbers.normalizeUpdate("  ", "678123456", Kind.CM, "Tél")).isNull();
        // Valeur modifiée et invalide : 400.
        assertThatThrownBy(() -> PhoneNumbers.normalizeUpdate("12345", "678123456", Kind.CM, "Tél"))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Tél : " + PhoneNumbers.ERR_TOO_SHORT);
        assertThatThrownBy(() -> PhoneNumbers.normalizeUpdate("12345", null, Kind.CM, "Tél"))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void valeurToleranteKernel() {
        assertThat(PhoneNumbers.toE164OrRaw("678123456")).isEqualTo("+237678123456");
        assertThat(PhoneNumbers.toE164OrRaw("+33 6 12 34 56 78")).isEqualTo("+33612345678");
        assertThat(PhoneNumbers.toE164OrRaw(" n/a ")).isEqualTo("n/a");
        assertThat(PhoneNumbers.toE164OrRaw("  ")).isNull();
        assertThat(PhoneNumbers.toE164OrRaw(null)).isNull();
    }

    @Test
    void masquage() {
        assertThat(PhoneNumbers.mask("+237690000045")).isEqualTo("+2376******45");
        assertThat(PhoneNumbers.mask("+237 6 90 00 00 45")).isEqualTo("+2376******45");
        assertThat(PhoneNumbers.mask("123")).isEqualTo("***");
        assertThat(PhoneNumbers.mask(null)).isEqualTo("***");
    }

    @Test
    void motifPermissifDesDto() {
        assertThat("+237 6 78-12.34 (56)".matches(PhoneNumbers.LENIENT_PATTERN)).isTrue();
        assertThat("".matches(PhoneNumbers.LENIENT_PATTERN)).isTrue();
        assertThat("06abc".matches(PhoneNumbers.LENIENT_PATTERN)).isFalse();
    }
}
