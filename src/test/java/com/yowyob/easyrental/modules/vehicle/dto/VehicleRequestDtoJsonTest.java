package com.yowyob.easyrental.modules.vehicle.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

/**
 * Formulaire véhicule : année de production et expiration de l'assurance facultatives (null ou vides).
 */
class VehicleRequestDtoJsonTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void shouldAcceptNullYearAndInsuranceExpiry() throws Exception {
        String json = "{\"licence_plate\":\"LT-456-CE\",\"vin_number\":null,\"year_production\":null,"
                + "\"insurance_details\":{\"provider\":\"\",\"policy_number\":\"\",\"expiry\":null}}";

        VehicleRequestDTO dto = mapper.readValue(json, VehicleRequestDTO.class);

        assertThat(dto.licencePlate()).isEqualTo("LT-456-CE");
        assertThat(dto.vinNumber()).isNull();
        assertThat(dto.yearProduction()).isNull();
        assertThat(dto.insuranceDetails().expiry()).isNull();
    }

    @Test
    void shouldAcceptEmptyStringsForDates() throws Exception {
        String json = "{\"licence_plate\":\"LT-456-CE\",\"year_production\":\"\","
                + "\"insurance_details\":{\"expiry\":\"\"}}";

        VehicleRequestDTO dto = mapper.readValue(json, VehicleRequestDTO.class);

        assertThat(dto.yearProduction()).isNull();
        assertThat(dto.insuranceDetails().expiry()).isNull();
    }

    @Test
    void shouldStillReadIsoDates() throws Exception {
        String json = "{\"year_production\":\"2019-01-01T00:00:00\","
                + "\"insurance_details\":{\"expiry\":\"2027-06-30T00:00:00.000Z\"}}";

        VehicleRequestDTO dto = mapper.readValue(json, VehicleRequestDTO.class);

        assertThat(dto.yearProduction().getYear()).isEqualTo(2019);
        assertThat(dto.insuranceDetails().expiry()).isNotNull();
    }

    @Test
    void shouldReadPricesAtCreation() throws Exception {
        String json = "{\"licence_plate\":\"LT-456-CE\",\"price_per_day\":25000,\"price_per_hour\":null}";

        VehicleRequestDTO dto = mapper.readValue(json, VehicleRequestDTO.class);

        assertThat(dto.pricePerDay()).isEqualByComparingTo("25000");
        assertThat(dto.pricePerHour()).isNull();
    }

    @Test
    void storedEquipmentWithRemovedKeysIsStillReadable() throws Exception {
        ObjectMapper strict = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        String stored = "{\"air_condition\":true,\"seat_belt\":true,\"water\":false,\"child_seat\":true}";

        FonctionnalitiesDTO dto = strict.readValue(stored, FonctionnalitiesDTO.class);

        assertThat(dto.air_condition()).isTrue();
        assertThat(dto.child_seat()).isTrue();
        assertThat(dto.gps()).isFalse();
    }
}
