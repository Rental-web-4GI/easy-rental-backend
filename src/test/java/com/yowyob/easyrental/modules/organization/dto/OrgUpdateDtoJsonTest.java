package com.yowyob.easyrental.modules.organization.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.junit.jupiter.api.Test;

/**
 * Contrat JSON du profil d'organisation : snake_case (configuration Jackson globale) et alias camelCase.
 */
class OrgUpdateDtoJsonTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void shouldReadSnakeCaseCompoundFields() throws Exception {
        String json = "{\"name\":\"Kmer Auto\",\"postal_code\":\"00237\",\"logo_url\":\"media/logo.png\","
                + "\"registration_number\":\"RC/DLA/2020/B/1234\",\"tax_number\":\"M000123456789A\","
                + "\"is_driver_booking_required\":true}";

        OrgUpdateDTO dto = mapper.readValue(json, OrgUpdateDTO.class);

        assertCompoundFields(dto);
    }

    @Test
    void shouldAcceptCamelCaseAliases() throws Exception {
        String json = "{\"name\":\"Kmer Auto\",\"postalCode\":\"00237\",\"logoUrl\":\"media/logo.png\","
                + "\"registrationNumber\":\"RC/DLA/2020/B/1234\",\"taxNumber\":\"M000123456789A\","
                + "\"isDriverBookingRequired\":true}";

        OrgUpdateDTO dto = mapper.readValue(json, OrgUpdateDTO.class);

        assertCompoundFields(dto);
    }

    private static void assertCompoundFields(OrgUpdateDTO dto) {
        assertThat(dto.name()).isEqualTo("Kmer Auto");
        assertThat(dto.postalCode()).isEqualTo("00237");
        assertThat(dto.logoUrl()).isEqualTo("media/logo.png");
        assertThat(dto.registrationNumber()).isEqualTo("RC/DLA/2020/B/1234");
        assertThat(dto.taxNumber()).isEqualTo("M000123456789A");
        assertThat(dto.isDriverBookingRequired()).isTrue();
    }
}
