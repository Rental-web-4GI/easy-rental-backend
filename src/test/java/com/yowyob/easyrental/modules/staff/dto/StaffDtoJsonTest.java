package com.yowyob.easyrental.modules.staff.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Contrat JSON des formulaires employé : snake_case (configuration Jackson globale) et alias camelCase.
 */
class StaffDtoJsonTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final UUID agencyId = UUID.randomUUID();
    private final UUID posteId = UUID.randomUUID();

    @Test
    void updateDtoShouldReadSnakeCaseAgencyAndPoste() throws Exception {
        String json = "{\"firstname\":\"Awa\",\"lastname\":\"Ndiaye\",\"agency_id\":\"" + agencyId
                + "\",\"poste_id\":\"" + posteId + "\",\"status\":\"ACTIVE\"}";

        StaffUpdateDTO dto = mapper.readValue(json, StaffUpdateDTO.class);

        assertThat(dto.agencyId()).isEqualTo(agencyId);
        assertThat(dto.posteId()).isEqualTo(posteId);
        assertThat(dto.firstname()).isEqualTo("Awa");
        assertThat(dto.status()).isEqualTo("ACTIVE");
    }

    @Test
    void updateDtoShouldAcceptCamelCaseAliases() throws Exception {
        String json = "{\"firstname\":\"Awa\",\"agencyId\":\"" + agencyId + "\",\"posteId\":\"" + posteId + "\"}";

        StaffUpdateDTO dto = mapper.readValue(json, StaffUpdateDTO.class);

        assertThat(dto.agencyId()).isEqualTo(agencyId);
        assertThat(dto.posteId()).isEqualTo(posteId);
    }

    @Test
    void requestDtoShouldAcceptBothNamings() throws Exception {
        String snake = "{\"email\":\"a@b.cm\",\"agency_id\":\"" + agencyId + "\",\"poste_id\":\"" + posteId + "\"}";
        String camel = "{\"email\":\"a@b.cm\",\"agencyId\":\"" + agencyId + "\",\"posteId\":\"" + posteId + "\"}";

        StaffRequestDTO fromSnake = mapper.readValue(snake, StaffRequestDTO.class);
        StaffRequestDTO fromCamel = mapper.readValue(camel, StaffRequestDTO.class);

        assertThat(fromSnake.agencyId()).isEqualTo(agencyId);
        assertThat(fromSnake.posteId()).isEqualTo(posteId);
        assertThat(fromCamel.agencyId()).isEqualTo(agencyId);
        assertThat(fromCamel.posteId()).isEqualTo(posteId);
    }
}
